#!/usr/bin/env python3
"""
Resumable local ComfyUI batch generator for unique painterly RPG item icons.

Reads every gettable item from PostgreSQL `content.items`, generates a unique
hand-painted RPG icon from each item's name and description via local ComfyUI
(DreamShaper XL Turbo on AMD ROCm / CUDA), removes the white background cleanly
into a 256x256 transparent RGBA PNG under `Client/assets/art/items/item_<id>.png`,
and regenerates `Client/src/features/ui/ItemArtResolver.Generated.cs` with strict
1-to-1 `content.items.id -> "item_<id>"` mappings.
"""

from __future__ import annotations

import argparse
import collections
import io
import json
import os
import re
import sys
import time
from pathlib import Path
from typing import Dict, List, Optional, Set, Tuple

import psycopg
import requests
from PIL import Image
from rembg import new_session, remove as rembg_remove

REPO_ROOT = Path(__file__).resolve().parent.parent
ITEMS_OUT_DIR = REPO_ROOT / "Client" / "assets" / "art" / "items"
GENERATED_CS_PATH = REPO_ROOT / "Client" / "src" / "features" / "ui" / "ItemArtResolver.Generated.cs"

# Exact bespoke hand-crafted icons already present in ItemArtResolver.ByExactName
EXISTING_BESPOKE_NAMES: Set[str] = {
    "rusty short sword",
    "iron longsword",
    "steel broadsword",
    "keen dagger",
    "oak quarterstaff",
    "iron mace",
    "battle axe",
    "elven rapier",
    "leather jerkin",
    "studded leather armor",
    "chainmail hauberk",
    "wooden buckler",
    "iron kite shield",
    "cloth robe",
    "leather boots",
    "iron helm",
    "wolf pelt cloak",
    "silver ring of warding",
    "torch",
    "minor healing potion",
    "hunting shortbow",
}

RING_LIKE_WORDS = (
    "ring", "bracelet", "collar", "crown", "circlet", "hoop", "earring",
    "anklet", "torc", "torque", "choker", "necklace", "amulet", "bangle",
)

NEGATIVE_PROMPT = (
    "text, letters, watermark, signature, frame, border, ui box, "
    "drop shadow, cast shadow, floor shadow, grey background, gradient background, studio backdrop, dark background, "
    "background scenery, room, table, grass, "
    "hands holding, person, face, character, mannequin, body, "
    "blurry, lowres, jpeg artifacts, photo, photorealistic, 3d render, plastic"
)


def clean_description(desc: Optional[str]) -> str:
    if not desc:
        return ""
    text = desc.strip()
    if text.upper().startswith("FILE DESCRIPTION"):
        return ""
    # Collapse whitespace and trim overly verbose lore to keep CLIP tokens focused on visuals
    text = re.sub(r"\s+", " ", text)
    if len(text) > 220:
        cut = text[:220].rsplit(" ", 1)[0]
        text = cut.rstrip(".,;:") + "."
    return text


def build_prompt(name: str, description: Optional[str]) -> str:
    clean_name = re.sub(r"\s+", " ", (name or "").strip())
    clean_desc = clean_description(description)
    subject = f"{clean_name}, {clean_desc}" if clean_desc else clean_name
    return (
        f"hand-painted dark fantasy RPG inventory icon of {subject}, "
        "crisp dark ink outlines, rich painterly oil brushwork, warm dramatic shading and metallic highlights, "
        "single centered object with generous margin, isolated on a pure flat solid white background, "
        "game item illustration, clean silhouette, high detail"
    )


def build_comfy_workflow(
    checkpoint: str,
    positive_prompt: str,
    negative_prompt: str,
    seed: int,
    width: int,
    height: int,
    steps: int,
    cfg: float,
) -> Dict:
    return {
        "3": {
            "class_type": "KSampler",
            "inputs": {
                "seed": seed,
                "steps": steps,
                "cfg": cfg,
                "sampler_name": "dpmpp_sde",
                "scheduler": "karras",
                "denoise": 1.0,
                "model": ["4", 0],
                "positive": ["6", 0],
                "negative": ["7", 0],
                "latent_image": ["5", 0],
            },
        },
        "4": {
            "class_type": "CheckpointLoaderSimple",
            "inputs": {"ckpt_name": checkpoint},
        },
        "5": {
            "class_type": "EmptyLatentImage",
            "inputs": {"width": width, "height": height, "batch_size": 1},
        },
        "6": {
            "class_type": "CLIPTextEncode",
            "inputs": {"text": positive_prompt, "clip": ["4", 1]},
        },
        "7": {
            "class_type": "CLIPTextEncode",
            "inputs": {"text": negative_prompt, "clip": ["4", 1]},
        },
        "8": {
            "class_type": "VAEDecode",
            "inputs": {"samples": ["3", 0], "vae": ["4", 2]},
        },
        "9": {
            "class_type": "SaveImage",
            "inputs": {"filename_prefix": "mud_item_tmp", "images": ["8", 0]},
        },
    }


def generate_via_comfyui(
    comfy_url: str,
    workflow: Dict,
    timeout_s: int = 180,
) -> bytes:
    resp = requests.post(f"{comfy_url}/prompt", json={"prompt": workflow}, timeout=30)
    resp.raise_for_status()
    prompt_id = resp.json()["prompt_id"]

    deadline = time.time() + timeout_s
    while time.time() < deadline:
        hist = requests.get(f"{comfy_url}/history/{prompt_id}", timeout=30)
        hist.raise_for_status()
        data = hist.json()
        if prompt_id in data:
            entry = data[prompt_id]
            outputs = entry.get("outputs", {})
            for node_out in outputs.values():
                images = node_out.get("images")
                if images:
                    img_info = images[0]
                    params = {
                        "filename": img_info["filename"],
                        "subfolder": img_info.get("subfolder", ""),
                        "type": img_info.get("type", "output"),
                    }
                    img_resp = requests.get(f"{comfy_url}/view", params=params, timeout=30)
                    img_resp.raise_for_status()
                    return img_resp.content
            status = entry.get("status", {})
            if status.get("status_str") == "error":
                raise RuntimeError(f"ComfyUI execution error: {status}")
        time.sleep(0.25)

    raise TimeoutError(f"Timed out waiting for ComfyUI prompt {prompt_id}")


def process_to_transparent_png(
    raw_bytes: bytes,
    dst_path: Path,
    rembg_session,
    target_size: int = 256,
) -> None:
    cutout_bytes = rembg_remove(raw_bytes, session=rembg_session)
    img = Image.open(io.BytesIO(cutout_bytes)).convert("RGBA")

    # Trim any near-zero alpha noise so bounding box is tight
    alpha = img.getchannel("A")
    mask = alpha.point(lambda a: 255 if a > 16 else 0)
    bbox = mask.getbbox()
    if bbox is None:
        bbox = (0, 0, img.width, img.height)
    cropped = img.crop(bbox)
    bw, bh = cropped.size
    side = max(bw, bh)
    pad = max(1, int(side * 0.06))
    canvas_side = side + pad * 2

    canvas = Image.new("RGBA", (canvas_side, canvas_side), (0, 0, 0, 0))
    canvas.paste(cropped, ((canvas_side - bw) // 2, (canvas_side - bh) // 2))
    out_img = canvas.resize((target_size, target_size), Image.Resampling.LANCZOS)

    dst_path.parent.mkdir(parents=True, exist_ok=True)
    tmp_path = dst_path.with_suffix(".tmp.png")
    out_img.save(tmp_path, format="PNG", optimize=True)
    tmp_path.replace(dst_path)


def write_generated_resolver_cs(items_dir: Path, cs_path: Path) -> int:
    item_ids: List[int] = []
    for p in items_dir.glob("item_*.png"):
        m = re.fullmatch(r"item_(\d+)\.png", p.name)
        if m:
            item_ids.append(int(m.group(1)))
    item_ids.sort()

    lines = [
        "// <auto-generated>",
        "// Generated by tools/generate_item_art.py — strict 1-to-1 PostgreSQL content.items.id -> unique item art key.",
        "// </auto-generated>",
        "",
        "namespace MudReimagined.Features.UI;",
        "",
        "public static partial class ItemArtResolver",
        "{",
        "    private static readonly Dictionary<int, string> ByPostgresItemId = new()",
        "    {",
    ]
    for item_id in item_ids:
        lines.append(f'        [{item_id}] = "item_{item_id}",')
    lines.extend([
        "    };",
        "}",
        "",
    ])

    tmp = cs_path.with_suffix(".cs.tmp")
    tmp.write_text("\n".join(lines), encoding="utf-8")
    tmp.replace(cs_path)
    return len(item_ids)


def fetch_items(dsn: str, include_non_gettable: bool, only_ids: Optional[List[int]]) -> List[Tuple[int, str, Optional[str]]]:
    with psycopg.connect(dsn) as conn:
        with conn.cursor() as cur:
            if only_ids:
                cur.execute(
                    "SELECT id, name, description FROM content.items WHERE id = ANY(%s) ORDER BY id",
                    (only_ids,),
                )
            elif include_non_gettable:
                cur.execute("SELECT id, name, description FROM content.items ORDER BY id")
            else:
                cur.execute("SELECT id, name, description FROM content.items WHERE gettable = 1 ORDER BY id")
            return [(int(r[0]), (r[1] or "").strip(), r[2]) for r in cur.fetchall()]


def main() -> int:
    parser = argparse.ArgumentParser(description="Generate unique painterly RPG item icons from PostgreSQL via ComfyUI.")
    parser.add_argument("--comfy-url", default="http://127.0.0.1:8188")
    parser.add_argument("--dsn", default=os.environ.get("MUD_PG_DSN", "host=localhost port=5432 dbname=mud_reimagined user=postgres password=postgres"))
    parser.add_argument("--checkpoint", default="DreamShaperXL_Turbo_v2_1.safetensors")
    parser.add_argument("--width", type=int, default=768)
    parser.add_argument("--height", type=int, default=768)
    parser.add_argument("--steps", type=int, default=6)
    parser.add_argument("--cfg", type=float, default=2.0)
    parser.add_argument("--limit", type=int, default=0, help="Max new items to generate in this run (0 = all remaining)")
    parser.add_argument("--ids", default="", help="Optional comma-separated content.items.id list to generate")
    parser.add_argument("--include-non-gettable", action="store_true")
    parser.add_argument("--overwrite", action="store_true", help="Regenerate even if item_<id>.png already exists")
    parser.add_argument("--sync-every", type=int, default=25, help="Update ItemArtResolver.Generated.cs every N items")
    args = parser.parse_args()

    only_ids = [int(x.strip()) for x in args.ids.split(",") if x.strip()] if args.ids else None
    rows = fetch_items(args.dsn, args.include_non_gettable, only_ids)
    print(f"Loaded {len(rows)} items from PostgreSQL content.items.", flush=True)

    # Filter out already-generated items and bespoke exact-name items
    todo: List[Tuple[int, str, Optional[str]]] = []
    skipped_existing = 0
    skipped_bespoke = 0
    for item_id, name, desc in rows:
        if not name:
            continue
        if not args.overwrite and name.lower() in EXISTING_BESPOKE_NAMES and not only_ids:
            skipped_bespoke += 1
            continue
        dst = ITEMS_OUT_DIR / f"item_{item_id}.png"
        if not args.overwrite and dst.exists():
            skipped_existing += 1
            continue
        todo.append((item_id, name, desc))

    if args.limit > 0:
        todo = todo[: args.limit]

    print(
        f"Queue: {len(todo)} to generate (skipped {skipped_existing} existing PNGs, {skipped_bespoke} bespoke exact-name icons).",
        flush=True,
    )

    if not todo:
        total_reg = write_generated_resolver_cs(ITEMS_OUT_DIR, GENERATED_CS_PATH)
        print(f"Nothing to generate. Synced {total_reg} entries to {GENERATED_CS_PATH}.", flush=True)
        return 0

    print("Loading rembg neural background-removal model (isnet-general-use)...", flush=True)
    rembg_session = new_session("isnet-general-use")

    generated = 0
    failed = 0
    t_start = time.time()

    for idx, (item_id, name, desc) in enumerate(todo, start=1):
        t0 = time.time()
        prompt = build_prompt(name, desc)
        workflow = build_comfy_workflow(
            checkpoint=args.checkpoint,
            positive_prompt=prompt,
            negative_prompt=NEGATIVE_PROMPT,
            seed=100000 + item_id,
            width=args.width,
            height=args.height,
            steps=args.steps,
            cfg=args.cfg,
        )
        dst = ITEMS_OUT_DIR / f"item_{item_id}.png"

        try:
            raw_bytes = generate_via_comfyui(args.comfy_url, workflow)
            process_to_transparent_png(raw_bytes, dst, rembg_session=rembg_session, target_size=256)
            generated += 1
            dt = time.time() - t0
            elapsed = time.time() - t_start
            avg = elapsed / generated
            eta_m = (avg * (len(todo) - idx)) / 60.0
            print(
                f"[{idx}/{len(todo)}] OK item_{item_id}.png ({name}) in {dt:.2f}s | avg {avg:.2f}s | ETA {eta_m:.1f}m",
                flush=True,
            )
            if generated % args.sync_every == 0:
                total_reg = write_generated_resolver_cs(ITEMS_OUT_DIR, GENERATED_CS_PATH)
                print(f"  -> Synced {total_reg} generated mappings to {GENERATED_CS_PATH.name}", flush=True)
        except Exception as exc:
            failed += 1
            print(f"[{idx}/{len(todo)}] ERROR item_{item_id} ({name}): {exc}", file=sys.stderr, flush=True)

    total_reg = write_generated_resolver_cs(ITEMS_OUT_DIR, GENERATED_CS_PATH)
    print(
        f"Done! Generated={generated}, Failed={failed}, Total registered in {GENERATED_CS_PATH.name}={total_reg}.",
        flush=True,
    )
    return 0 if failed == 0 else 1


if __name__ == "__main__":
    raise SystemExit(main())

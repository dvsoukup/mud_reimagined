#!/usr/bin/env python3
"""
Resumable local ComfyUI batch generator for unique painterly RPG monster & NPC cutouts.

Reads every mob/NPC from PostgreSQL `content.monsters`, generates a unique hand-painted
dark-fantasy RPG full-body character/creature illustration from each mob's name and
description via local ComfyUI (DreamShaper XL Turbo on AMD ROCm / CUDA), removes the
white background cleanly via rembg, crops tightly to the character bounding box so feet
sit cleanly on the 3D diorama ground plane, saves a transparent RGBA PNG under
`Client/assets/art/monsters/monster_<id>.png`, and regenerates
`Client/src/features/ui/MonsterArtResolver.Generated.cs` with strict 1-to-1
`content.monsters.id -> "monster_<id>"` mappings.
"""

from __future__ import annotations

import argparse
from concurrent.futures import Future, ThreadPoolExecutor
import io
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
MONSTERS_OUT_DIR = REPO_ROOT / "Client" / "assets" / "art" / "monsters"
GENERATED_CS_PATH = REPO_ROOT / "Client" / "src" / "features" / "ui" / "MonsterArtResolver.Generated.cs"

# Existing bespoke hand-crafted monster cutouts preserved in MonsterArtResolver.ByExactName
EXISTING_BESPOKE_NAMES: Set[str] = {
    "orc rogue",
    "shadow wolf",
}

WIDE_CREATURE_WORDS = (
    "wolf", "hound", "dog", "rat", "spider", "bear", "cat", "panther", "tiger", "lion",
    "boar", "pig", "snake", "serpent", "worm", "lashworm", "bug", "beetle", "filthbug",
    "scorpion", "crab", "turtle", "lizard", "croc", "alligator", "horse", "steed", "stag",
    "deer", "elk", "bull", "cow", "ox", "ram", "goat", "sheep", "fox", "hyena", "jackal",
    "dragon", "drake", "wyvern", "griffin", "gryphon", "manticore", "chimera", "hydra",
    "slime", "ooze", "blob", "jelly", "carrion beast", "crawler", "centipede",
)

NEGATIVE_PROMPT = (
    "text, letters, watermark, signature, frame, border, ui box, "
    "cropped, cut off, bust, portrait only, close-up face, missing feet, "
    "multiple characters, two characters, crowd, group, "
    "base, pedestal, rocky ground, floor, dirt, rubble, "
    "drop shadow, cast shadow, floor shadow, grey background, gradient background, "
    "studio backdrop, dark background, background scenery, room, ground, grass, "
    "blurry, lowres, jpeg artifacts, photo, photorealistic, 3d render, plastic"
)


def clean_description(desc: Optional[str]) -> str:
    if not desc:
        return ""
    text = desc.strip()
    if text.upper().startswith("FILE DESCRIPTION"):
        return ""
    text = re.sub(r"\s+", " ", text)
    if len(text) > 260:
        cut = text[:260].rsplit(" ", 1)[0]
        text = cut.rstrip(".,;:") + "."
    return text


def is_wide_creature(name: str, desc: str) -> bool:
    hay = f"{name} {desc}".lower()
    return any(w in hay for w in WIDE_CREATURE_WORDS)


def is_peaceful_npc(mob_type: int, alignment: int, name: str) -> bool:
    # In Paramud content.monsters, type == 3 is typically named/town NPCs, alignment == 4 is guard/lawful NPC
    if mob_type == 3:
        return True
    if alignment == 4 and not is_wide_creature(name, ""):
        return True
    return False


def build_prompt(
    name: str,
    description: Optional[str],
    mob_type: int,
    alignment: int,
    undead: int,
) -> Tuple[str, int, int]:
    clean_name = re.sub(r"\s+", " ", (name or "").strip())
    clean_desc = clean_description(description)

    subject = f"{clean_name}, {clean_desc}" if clean_desc else clean_name
    if undead and "undead" not in subject.lower() and "skeleton" not in subject.lower() and "zombie" not in subject.lower():
        subject = f"undead {subject}"

    wide = is_wide_creature(clean_name, clean_desc)
    peaceful = is_peaceful_npc(mob_type, alignment, clean_name)

    if wide:
        pose = "full body visible from head to tail and paws, dynamic predatory stance"
        width, height = 832, 768
    elif peaceful:
        pose = "full body standing head to toe with boots or feet fully visible, character portrait stance"
        width, height = 704, 896
    else:
        pose = "full body standing head to toe with feet fully visible, dynamic combat-ready stance"
        width, height = 704, 896

    prompt = (
        f"hand-painted dark fantasy RPG character illustration of {subject}, "
        "crisp dark ink outlines, rich painterly oil brushwork, warm dramatic shading, "
        f"single centered figure, {pose}, "
        "isolated on a pure flat solid white background, "
        "tabletop RPG cutout sprite, clean silhouette, high detail"
    )
    return prompt, width, height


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
            "inputs": {"filename_prefix": "mud_monster_tmp", "images": ["8", 0]},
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


def process_to_cutout_png(
    raw_bytes: bytes,
    dst_path: Path,
    rembg_session,
    max_dim: int = 512,
) -> None:
    """
    Removes the white background cleanly and tightly crops to the alpha bounding box
    (preserving aspect ratio so feet sit cleanly on Y=0 in AnimatedEntityCutout),
    then scales so the longest side is at most `max_dim` pixels.
    """
    cutout_bytes = rembg_remove(raw_bytes, session=rembg_session)
    img = Image.open(io.BytesIO(cutout_bytes)).convert("RGBA")

    # Trim near-zero alpha noise so bounding box is tight to the sprite silhouette
    alpha = img.getchannel("A")
    mask = alpha.point(lambda a: 255 if a > 20 else 0)
    bbox = mask.getbbox()
    if bbox is None:
        bbox = (0, 0, img.width, img.height)
    cropped = img.crop(bbox)

    bw, bh = cropped.size
    scale = min(1.0, max_dim / float(max(bw, bh, 1)))
    if scale < 1.0:
        new_w = max(1, int(round(bw * scale)))
        new_h = max(1, int(round(bh * scale)))
        out_img = cropped.resize((new_w, new_h), Image.Resampling.LANCZOS)
    else:
        out_img = cropped

    from clean_monster_cutouts import clean_cutout_image
    out_img = clean_cutout_image(out_img)

    dst_path.parent.mkdir(parents=True, exist_ok=True)
    tmp_path = dst_path.with_suffix(".tmp.png")
    out_img.save(tmp_path, format="PNG", optimize=True)
    tmp_path.replace(dst_path)


def write_generated_resolver_cs(
    monsters_dir: Path,
    cs_path: Path,
    id_to_name: Dict[int, str],
) -> int:
    monster_ids: List[int] = []
    for p in monsters_dir.glob("monster_*.png"):
        m = re.fullmatch(r"monster_(\d+)\.png", p.name)
        if m:
            monster_ids.append(int(m.group(1)))
    monster_ids.sort()

    name_to_key: Dict[str, str] = {}
    for mid in monster_ids:
        raw_name = id_to_name.get(mid, "")
        norm = re.sub(r"\s+", " ", raw_name.strip()).lower()
        if norm and norm not in EXISTING_BESPOKE_NAMES and norm not in name_to_key:
            name_to_key[norm] = f"monster_{mid}"

    lines = [
        "// <auto-generated>",
        "// Generated by tools/generate_monster_art.py — strict 1-to-1 PostgreSQL content.monsters.id -> unique monster/NPC art key.",
        "// </auto-generated>",
        "",
        "namespace MudReimagined.Features.UI;",
        "",
        "public static partial class MonsterArtResolver",
        "{",
        "    private static readonly Dictionary<int, string> ByPostgresMonsterId = new()",
        "    {",
    ]
    for mid in monster_ids:
        lines.append(f'        [{mid}] = "monster_{mid}",')
    lines.extend([
        "    };",
        "",
        "    private static readonly Dictionary<string, string> ByNormalizedName = new(StringComparer.OrdinalIgnoreCase)",
        "    {",
    ])
    for norm_name in sorted(name_to_key.keys()):
        escaped = norm_name.replace("\\", "\\\\").replace('"', '\\"')
        lines.append(f'        ["{escaped}"] = "{name_to_key[norm_name]}",')
    lines.extend([
        "    };",
        "}",
        "",
    ])

    tmp = cs_path.with_suffix(".cs.tmp")
    tmp.write_text("\n".join(lines), encoding="utf-8")
    tmp.replace(cs_path)
    return len(monster_ids)


def fetch_monsters(
    dsn: str,
    only_ids: Optional[List[int]],
) -> List[Tuple[int, str, Optional[str], int, int, int]]:
    with psycopg.connect(dsn) as conn:
        with conn.cursor() as cur:
            if only_ids:
                cur.execute(
                    "SELECT id, name, description, COALESCE(type, 0), COALESCE(alignment, 2), COALESCE(undead, 0) "
                    "FROM content.monsters WHERE id = ANY(%s) ORDER BY id",
                    (only_ids,),
                )
            else:
                cur.execute(
                    "SELECT id, name, description, COALESCE(type, 0), COALESCE(alignment, 2), COALESCE(undead, 0) "
                    "FROM content.monsters ORDER BY id"
                )
            return [
                (int(r[0]), (r[1] or "").strip(), r[2], int(r[3]), int(r[4]), int(r[5]))
                for r in cur.fetchall()
            ]


def main() -> int:
    parser = argparse.ArgumentParser(
        description="Generate unique painterly RPG monster & NPC cutouts from PostgreSQL content.monsters via ComfyUI."
    )
    parser.add_argument("--comfy-url", default="http://127.0.0.1:8188")
    parser.add_argument(
        "--dsn",
        default=os.environ.get(
            "MUD_PG_DSN",
            "host=localhost port=5432 dbname=mud_reimagined user=postgres password=postgres",
        ),
    )
    parser.add_argument("--checkpoint", default="DreamShaperXL_Turbo_v2_1.safetensors")
    parser.add_argument("--steps", type=int, default=6)
    parser.add_argument("--cfg", type=float, default=2.0)
    parser.add_argument("--max-dim", type=int, default=512, help="Max width or height of cropped cutout PNG")
    parser.add_argument("--limit", type=int, default=0, help="Max new monsters to generate in this run (0 = all remaining)")
    parser.add_argument("--ids", default="", help="Optional comma-separated content.monsters.id list to generate")
    parser.add_argument("--overwrite", action="store_true", help="Regenerate even if monster_<id>.png already exists")
    parser.add_argument("--sync-every", type=int, default=25, help="Update MonsterArtResolver.Generated.cs every N mobs")
    parser.add_argument("--sync-only", action="store_true", help="Only regenerate MonsterArtResolver.Generated.cs from existing PNGs")
    args = parser.parse_args()

    all_rows = fetch_monsters(args.dsn, only_ids=None)
    id_to_name = {r[0]: r[1] for r in all_rows}

    if args.sync_only:
        total_reg = write_generated_resolver_cs(MONSTERS_OUT_DIR, GENERATED_CS_PATH, id_to_name)
        print(f"Synced {total_reg} monster entries to {GENERATED_CS_PATH}.", flush=True)
        return 0

    only_ids = [int(x.strip()) for x in args.ids.split(",") if x.strip()] if args.ids else None
    rows = [r for r in all_rows if r[0] in set(only_ids)] if only_ids else all_rows
    print(f"Loaded {len(rows)} monsters/NPCs from PostgreSQL content.monsters.", flush=True)

    todo: List[Tuple[int, str, Optional[str], int, int, int]] = []
    skipped_existing = 0
    skipped_bespoke = 0
    for mid, name, desc, mtype, align, undead in rows:
        if not name:
            continue
        if not args.overwrite and name.lower() in EXISTING_BESPOKE_NAMES and not only_ids:
            skipped_bespoke += 1
            continue
        dst = MONSTERS_OUT_DIR / f"monster_{mid}.png"
        if not args.overwrite and dst.exists():
            skipped_existing += 1
            continue
        todo.append((mid, name, desc, mtype, align, undead))

    if args.limit > 0:
        todo = todo[: args.limit]

    print(
        f"Queue: {len(todo)} to generate (skipped {skipped_existing} existing PNGs, {skipped_bespoke} bespoke cutouts).",
        flush=True,
    )

    if not todo:
        total_reg = write_generated_resolver_cs(MONSTERS_OUT_DIR, GENERATED_CS_PATH, id_to_name)
        print(f"Nothing to generate. Synced {total_reg} entries to {GENERATED_CS_PATH}.", flush=True)
        return 0

    print("Loading rembg neural background-removal model (isnet-general-use)...", flush=True)
    rembg_session = new_session("isnet-general-use")

    generated = 0
    failed = 0
    t_start = time.time()

    # Pipeline rembg CPU post-processing on a background worker while ComfyUI GPU generates the next image
    pending_post: Optional[Tuple[int, int, str, float, Future]] = None

    def flush_pending(final: bool = False) -> None:
        nonlocal generated, failed, pending_post
        if pending_post is None:
            return
        p_idx, p_mid, p_name, p_t0, fut = pending_post
        pending_post = None
        try:
            fut.result()
            generated += 1
            dt = time.time() - p_t0
            elapsed = time.time() - t_start
            avg = elapsed / generated
            eta_m = (avg * (len(todo) - p_idx)) / 60.0
            print(
                f"[{p_idx}/{len(todo)}] OK monster_{p_mid}.png ({p_name}) in {dt:.2f}s | avg {avg:.2f}s | ETA {eta_m:.1f}m",
                flush=True,
            )
            if not final and generated % args.sync_every == 0:
                total_reg = write_generated_resolver_cs(MONSTERS_OUT_DIR, GENERATED_CS_PATH, id_to_name)
                print(f"  -> Synced {total_reg} generated mappings to {GENERATED_CS_PATH.name}", flush=True)
        except Exception as exc:
            failed += 1
            print(f"[{p_idx}/{len(todo)}] ERROR monster_{p_mid} ({p_name}) post-process: {exc}", file=sys.stderr, flush=True)

    with ThreadPoolExecutor(max_workers=1) as post_pool:
        for idx, (mid, name, desc, mtype, align, undead) in enumerate(todo, start=1):
            t0 = time.time()
            prompt, width, height = build_prompt(name, desc, mtype, align, undead)
            workflow = build_comfy_workflow(
                checkpoint=args.checkpoint,
                positive_prompt=prompt,
                negative_prompt=NEGATIVE_PROMPT,
                seed=200000 + mid,
                width=width,
                height=height,
                steps=args.steps,
                cfg=args.cfg,
            )
            dst = MONSTERS_OUT_DIR / f"monster_{mid}.png"

            try:
                raw_bytes = generate_via_comfyui(args.comfy_url, workflow)
                flush_pending(final=False)
                fut = post_pool.submit(
                    process_to_cutout_png,
                    raw_bytes,
                    dst,
                    rembg_session,
                    args.max_dim,
                )
                pending_post = (idx, mid, name, t0, fut)
            except Exception as exc:
                flush_pending(final=False)
                failed += 1
                print(f"[{idx}/{len(todo)}] ERROR monster_{mid} ({name}): {exc}", file=sys.stderr, flush=True)

        flush_pending(final=True)

    total_reg = write_generated_resolver_cs(MONSTERS_OUT_DIR, GENERATED_CS_PATH, id_to_name)
    print(
        f"Done! Generated={generated}, Failed={failed}, Total registered in {GENERATED_CS_PATH.name}={total_reg}.",
        flush=True,
    )
    return 0 if failed == 0 else 1


if __name__ == "__main__":
    raise SystemExit(main())

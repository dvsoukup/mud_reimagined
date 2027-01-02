#!/usr/bin/env python3
"""
Fast parallel post-processor that removes white-background alpha fringing (halos),
stray disconnected dust islands, and zero-padding edge bleed from all generated
`Client/assets/art/monsters/monster_*.png` cutouts.

Why this is needed:
1. ComfyUI generates on a solid white background, so rembg leaves 1-2px of white-blended
   semi-transparent edge pixels. Under Godot's alpha-scissor shader (`ALPHA_SCISSOR_THRESHOLD = 0.42`)
   on a dark background, those edge pixels render as a visible white rim.
2. Zero-padding tight crops allow mipmaps/bilinear filtering to sample edge pixels right at
   the quad border. Adding a clean transparent margin (6px L/R/T, 2px bottom) and bleeding
   interior opaque RGB colors into all semi-transparent edge pixels eliminates both halos
   and edge slivers.
"""

from __future__ import annotations

import argparse
from concurrent.futures import ProcessPoolExecutor
from pathlib import Path
import time
from typing import List, Tuple

import numpy as np
from PIL import Image
from scipy import ndimage

REPO_ROOT = Path(__file__).resolve().parent.parent
MONSTERS_DIR = REPO_ROOT / "Client" / "assets" / "art" / "monsters"


def clean_cutout_image(img: Image.Image, pad_side: int = 6, pad_top: int = 6, pad_bottom: int = 2) -> Image.Image:
    rgba = np.array(img.convert("RGBA"), dtype=np.uint8)
    rgb = rgba[:, :, :3].astype(np.float32)
    alpha = rgba[:, :, 3]

    # 1. Remove tiny disconnected alpha dust islands (< 32 px) that rembg can leave near corners
    solid_mask = alpha > 40
    labeled, num_features = ndimage.label(solid_mask)
    if num_features > 1:
        sizes = ndimage.sum(solid_mask, labeled, range(1, num_features + 1))
        max_size = float(np.max(sizes)) if len(sizes) else 0.0
        min_keep = min(32.0, max_size * 0.05)
        keep_labels = np.where(sizes >= min_keep)[0] + 1
        keep_mask = np.isin(labeled, keep_labels)
        # Keep a 2px halo around kept components so antialiasing is preserved
        keep_dilated = ndimage.binary_dilation(keep_mask, iterations=2)
        alpha = np.where(keep_dilated, alpha, 0).astype(np.uint8)

    # 2. Identify core interior pixels that are genuinely opaque and NOT white-fringed
    #    Erode the opaque mask by 1px so the outermost 1px rim (which is often white-blended even at alpha=250)
    #    gets its color replaced from the clean interior pixel just inside it.
    opaque_raw = alpha >= 235
    eroded_1 = ndimage.binary_erosion(opaque_raw, iterations=1)
    # Only use eroded core if it didn't wipe out thin features (like whiskers/spears)
    # Also detect bright-white halo pixels on the outer 2px rim
    luma = 0.299 * rgb[:, :, 0] + 0.587 * rgb[:, :, 1] + 0.114 * rgb[:, :, 2]
    outer_rim_2 = (alpha > 0) & (~ndimage.binary_erosion(alpha >= 240, iterations=2))

    # Any pixel on the outer 2px rim that is suspiciously bright/desaturated (white background bleed)
    sat = np.max(rgb, axis=2) - np.min(rgb, axis=2)
    is_white_fringe = outer_rim_2 & (
        ((alpha < 240) & (luma > 135))
        | ((alpha < 255) & (luma > 175) & (sat < 45))
        | (outer_rim_2 & (~eroded_1) & (luma > 185) & (sat < 40))
    )

    # Erode alpha slightly where white fringe is detected and tighten the alpha ramp
    # so semi-transparent white-blended fuzz doesn't survive ALPHA_SCISSOR_THRESHOLD = 0.42
    new_alpha = alpha.astype(np.float32)
    # Remap alpha: anything below 95 -> 0, 95..235 -> 0..255
    new_alpha = np.clip((new_alpha - 95.0) * (255.0 / (235.0 - 95.0)), 0.0, 255.0)
    # Drop outright white-fringe outermost pixels
    outer_1 = (alpha > 0) & (~eroded_1)
    new_alpha = np.where(outer_1 & (luma > 195) & (sat < 40), 0.0, new_alpha)
    new_alpha_u8 = new_alpha.astype(np.uint8)

    # 3. Color decontamination / interior RGB bleed:
    #    Every non-core pixel (outer rim, semi-transparent, or white-fringed) inherits RGB
    #    from its nearest clean interior pixel via Euclidean distance transform!
    clean_interior = (new_alpha_u8 >= 240) & (~is_white_fringe) & eroded_1
    if not np.any(clean_interior):
        clean_interior = new_alpha_u8 >= 200
    if not np.any(clean_interior):
        clean_interior = new_alpha_u8 > 0

    if np.any(clean_interior):
        _, (ny, nx) = ndimage.distance_transform_edt(~clean_interior, return_indices=True)
        bleed_rgb = rgba[ny, nx, :3]
        # Replace RGB on all semi-transparent, transparent, or white-fringed pixels with clean interior RGB
        # (Bleeding RGB into transparent pixels also prevents dark/white bilinear mipmap fringes in Godot!)
        replace_mask = (~clean_interior)
        out_rgb = np.where(replace_mask[:, :, None], bleed_rgb, rgba[:, :, :3])
    else:
        out_rgb = rgba[:, :, :3]

    out_rgba = np.dstack([out_rgb, new_alpha_u8])
    cleaned = Image.fromarray(out_rgba, mode="RGBA")

    # 4. Tightly re-crop to non-zero alpha bbox, then add clean transparent safety margin
    mask = cleaned.getchannel("A").point(lambda a: 255 if a > 8 else 0)
    bbox = mask.getbbox()
    if bbox is not None:
        cleaned = cleaned.crop(bbox)

    w, h = cleaned.size
    canvas = Image.new("RGBA", (w + pad_side * 2, h + pad_top + pad_bottom), (0, 0, 0, 0))
    canvas.paste(cleaned, (pad_side, pad_top))
    return canvas


def process_one_file(path_str: str) -> Tuple[str, bool, str]:
    p = Path(path_str)
    try:
        with Image.open(p) as img:
            cleaned = clean_cutout_image(img)
        tmp = p.with_suffix(".clean.tmp.png")
        cleaned.save(tmp, format="PNG", optimize=True)
        tmp.replace(p)
        return (p.name, True, "")
    except Exception as exc:
        return (p.name, False, str(exc))


def main() -> int:
    parser = argparse.ArgumentParser(description="Remove white halo fringes and add edge padding to monster cutouts.")
    parser.add_argument("--ids", default="", help="Optional comma-separated monster IDs to clean (default: all monster_*.png)")
    parser.add_argument("--workers", type=int, default=8, help="Parallel worker processes")
    args = parser.parse_args()

    if args.ids:
        paths = [MONSTERS_DIR / f"monster_{x.strip()}.png" for x in args.ids.split(",") if x.strip()]
        paths = [p for p in paths if p.exists()]
    else:
        paths = sorted(MONSTERS_DIR.glob("monster_*.png"))

    print(f"Cleaning {len(paths)} monster cutouts using {args.workers} workers...", flush=True)
    t0 = time.time()
    ok = 0
    failed = 0

    with ProcessPoolExecutor(max_workers=args.workers) as pool:
        for idx, (name, success, err) in enumerate(pool.map(process_one_file, [str(p) for p in paths]), start=1):
            if success:
                ok += 1
            else:
                failed += 1
                print(f"  ERROR {name}: {err}", flush=True)
            if idx % 200 == 0 or idx == len(paths):
                dt = time.time() - t0
                print(f"  [{idx}/{len(paths)}] cleaned ({ok} ok, {failed} err) in {dt:.1f}s", flush=True)

    print(f"Done! Cleaned={ok}, Failed={failed} in {time.time() - t0:.1f}s.", flush=True)
    return 0 if failed == 0 else 1


if __name__ == "__main__":
    raise SystemExit(main())

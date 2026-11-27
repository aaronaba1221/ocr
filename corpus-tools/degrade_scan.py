#!/usr/bin/env python3
"""Apply a clearly labeled synthetic degradation to a public-domain scan.

    python3 degrade_scan.py --src /path/to/corpus/p01 --out /path/to/corpus --kind skew --degrees 2.5
    python3 degrade_scan.py --src .../p01 --out ... --kind low-light --gamma 1.8
    python3 degrade_scan.py --src .../p01 --out ... --kind blur --sigma 1.2
    python3 degrade_scan.py --src .../p01 --out ... --kind curve --amplitude 0.04

Writes <out>/<src-id>-syn-<kind>-<tag>/ containing:
  page.jpg     the degraded image
  gt.json      copy of the source GT (text is unchanged; "id" and "category" updated)
  gt_raw.txt   copy of the source transcription
  meta.json    parent id, inherited licence, and degradation.{synthetic:true, kind, params, seed}

These pages MUST be scored in a separate "synthetic" slice (CORPUS.md §3) and never mixed into
real-scan category averages. The source directory is not modified.

Requires Pillow. Deterministic given --seed (default 1). The curve/low-light/blur models are
simple image operations, not physical camera or book-scanner models.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import math
import pathlib
import shutil
import sys

from PIL import Image, ImageEnhance, ImageFilter

KIND_TO_CATEGORY = {
    "skew": "skewed",
    "low-light": "low-light",
    "curve": "curved / photo of a book",
    # blur is a diagnostic synthetic, not a primary corpus category; scored only in the synthetic slice.
    "blur": "synthetic-blur",
}


def sha256(path: pathlib.Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def tag_for(kind: str, params: dict) -> str:
    if kind == "skew":
        d = params["degrees"]
        return f"{d}deg".replace(".", "p").replace("-", "m")
    if kind == "low-light":
        return f"g{params['gamma']}".replace(".", "p")
    if kind == "blur":
        return f"s{params['sigma']}".replace(".", "p")
    if kind == "curve":
        return f"a{params['amplitude']}".replace(".", "p")
    raise ValueError(kind)


def degrade(img: Image.Image, kind: str, params: dict, seed: int) -> Image.Image:
    img = img.convert("RGB")
    if kind == "skew":
        # Expand the canvas with a paper-coloured background so rotation does not crop text.
        bg = tuple(int(round(c)) for c in _paper_color(img))
        return img.rotate(-params["degrees"], resample=Image.Resampling.BICUBIC, expand=True, fillcolor=bg)
    if kind == "low-light":
        # gamma > 1 darkens midtones (simple power law on 8-bit channels).
        gamma = params["gamma"]
        lut = [min(255, int(round(255 * ((i / 255) ** gamma)))) for i in range(256)]
        return img.point(lut * 3)
    if kind == "blur":
        return img.filter(ImageFilter.GaussianBlur(radius=params["sigma"]))
    if kind == "curve":
        return _curve(img, params["amplitude"])
    raise ValueError(kind)


def _paper_color(img: Image.Image) -> tuple[float, float, float]:
    # Median of a 4 px border: a stable "paper" colour for the rotated margin.
    w, h = img.size
    border = []
    px = img.load()
    for x in range(w):
        for y in (0, 1, 2, 3, h - 1, h - 2, h - 3, h - 4):
            border.append(px[x, y])
    for y in range(h):
        for x in (0, 1, 2, 3, w - 1, w - 2, w - 3, w - 4):
            border.append(px[x, y])
    channel = list(zip(*border))
    def med(ch):
        s = sorted(ch)
        return s[len(s) // 2]
    return med(channel[0]), med(channel[1]), med(channel[2])


def _curve(img: Image.Image, amplitude: float) -> Image.Image:
    """Horizontal cylindrical-ish warp: y' = y + A*H*sin(pi * x / W).

    A is a fraction of the page height (0.04 = 4 %). This is a labeled synthetic, not a
    physical page-curl model (no foreshortening, no lighting).
    """
    w, h = img.size
    src = img.load()
    out = Image.new("RGB", (w, h), tuple(int(round(c)) for c in _paper_color(img)))
    dst = out.load()
    amp = amplitude * h
    for x in range(w):
        shift = amp * math.sin(math.pi * x / max(w - 1, 1))
        for y in range(h):
            sy = y - shift
            y0 = int(math.floor(sy))
            y1 = y0 + 1
            t = sy - y0
            if 0 <= y0 < h and 0 <= y1 < h:
                a, b = src[x, y0], src[x, y1]
                dst[x, y] = tuple(int(round(a[c] * (1 - t) + b[c] * t)) for c in range(3))
            elif 0 <= y0 < h:
                dst[x, y] = src[x, y0]
    return out


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--src", required=True, help="source page directory (must contain page.jpg)")
    ap.add_argument("--out", required=True, help="corpus root to write the new page into")
    ap.add_argument("--kind", required=True, choices=sorted(KIND_TO_CATEGORY))
    ap.add_argument("--degrees", type=float, default=2.5, help="skew rotation in degrees (clockwise in the image is negative of PIL)")
    ap.add_argument("--gamma", type=float, default=1.8, help="low-light power-law gamma (>1 darkens)")
    ap.add_argument("--sigma", type=float, default=1.2, help="Gaussian blur radius, pixels")
    ap.add_argument("--amplitude", type=float, default=0.04, help="curve amplitude as a fraction of page height")
    ap.add_argument("--seed", type=int, default=1)
    args = ap.parse_args()

    src = pathlib.Path(args.src).resolve()
    out_root = pathlib.Path(args.out).resolve()
    jpg = src / "page.jpg"
    if not jpg.is_file():
        sys.exit(f"no page.jpg in {src}")

    params = {
        "skew": {"degrees": args.degrees},
        "low-light": {"gamma": args.gamma},
        "blur": {"sigma": args.sigma},
        "curve": {"amplitude": args.amplitude},
    }[args.kind]
    parent = src.name
    tag = tag_for(args.kind, params)
    dest_id = f"{parent}-syn-{args.kind}-{tag}"
    dest = out_root / dest_id
    dest.mkdir(parents=True, exist_ok=True)

    img = Image.open(jpg)
    degraded = degrade(img, args.kind, params, args.seed)
    dest_jpg = dest / "page.jpg"
    degraded.save(dest_jpg, format="JPEG", quality=92, optimize=True, subsampling=0)

    if (src / "gt_raw.txt").is_file():
        shutil.copy2(src / "gt_raw.txt", dest / "gt_raw.txt")
    if (src / "gt.json").is_file():
        gt = json.loads((src / "gt.json").read_text())
        gt["id"] = dest_id
        gt["category"] = KIND_TO_CATEGORY[args.kind]
        gt["reviewed"] = False  # geometry changed; a reviewer should still confirm nothing else drifted
        gt["parent"] = parent
        gt["synthetic"] = True
        (dest / "gt.json").write_text(json.dumps(gt, ensure_ascii=False, indent=2) + "\n")

    parent_meta = {}
    if (src / "meta.json").is_file():
        parent_meta = json.loads((src / "meta.json").read_text())
    meta = {
        "id": dest_id,
        "parent": parent,
        "source_note": "synthetic degradation of a public-domain scan; not a real camera capture",
        "inherited_meta": {k: parent_meta[k] for k in parent_meta if k in ("scan_license", "text_license", "commons_file", "wikisource_page", "rights") or "license" in k.lower()},
        "degradation": {
            "synthetic": True,
            "kind": args.kind,
            "params": params,
            "seed": args.seed,
            "tool": "corpus-tools/degrade_scan.py",
        },
        "page_sha256": sha256(dest_jpg),
        "parent_page_sha256": sha256(jpg),
    }
    (dest / "meta.json").write_text(json.dumps(meta, ensure_ascii=False, indent=2) + "\n")
    print(f"wrote {dest} ({degraded.size[0]}x{degraded.size[1]}) synthetic={args.kind} {params}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())

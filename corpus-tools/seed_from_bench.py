#!/usr/bin/env python3
"""Seed corpus v0 from the OCR benchmark pages. READ-ONLY on the benchmark directory.

    python3 seed_from_bench.py --bench /workspace/ocr-bench --out /workspace/ebook-app/ocr/corpus

For each benchmark page pNN it writes   <out>/pNN/{page.jpg, gt_raw.txt, gt.json, meta.json}   and <out>/corpus.lock.json.
gt.json is a SKELETON: paragraphs are split on blank lines and every role is BODY. A human must assign roles
(HEADER/FOOTER/PAGE_NUMBER/FOOTNOTE/HEADING/CAPTION/OTHER), fix paragraph breaks, and set "reviewed": true; the harness refuses to
score pages whose gt.json is not reviewed. gt_raw.txt is the benchmark ground truth unchanged (it contains running heads and
page numbers, so it is NOT speakable text).
Licences: scans public domain (Commons metadata); GT text CC BY-SA 4.0 (Wikisource) -> keep the corpus out of the shipped app.
"""
import argparse, hashlib, json, pathlib, shutil

COLUMNS = {"p04": 2, "p05": 2, "p06": 2}
CATEGORY = {  # benchmark page -> corpus category (CORPUS.md section 2)
    "p01": "clean", "p02": "footnotes", "p03": "footnotes", "p04": "multi-column", "p05": "multi-column", "p06": "multi-column",
    "p07": "low-light", "p08": "low-light", "p09": "non-latin-or-accented", "p10": "non-latin-or-accented",
    "p11": "non-latin-or-accented", "p12": "skewed",
}

def sha256(p: pathlib.Path) -> str:
    h = hashlib.sha256()
    with p.open("rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()

def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--bench", default="/workspace/ocr-bench")
    ap.add_argument("--out", required=True)
    a = ap.parse_args()
    bench, out = pathlib.Path(a.bench), pathlib.Path(a.out)
    manifest = json.loads((bench / "data" / "manifest.json").read_text())
    lock = {}
    for m in manifest:
        pid = m["id"]
        src = bench / "data" / "pages" / pid
        dst = out / pid
        dst.mkdir(parents=True, exist_ok=True)
        shutil.copy2(src / "page.jpg", dst / "page.jpg")
        raw = (src / "gt.txt").read_text()
        shutil.copy2(src / "gt.txt", dst / "gt_raw.txt")
        paras = [p.strip() for p in raw.split("\n\n") if p.strip()]
        gt = {
            "id": pid,
            "category": CATEGORY.get(pid, m["kind"]),
            "language": m.get("script", "en"),
            "columns": COLUMNS.get(pid, 1),
            "reviewed": False,
            "paragraphs": [{"id": f"q{i}", "role": "BODY", "text": t} for i, t in enumerate(paras)],
        }
        (dst / "gt.json").write_text(json.dumps(gt, ensure_ascii=False, indent=2))
        (dst / "meta.json").write_text(json.dumps({k: v for k, v in m.items() if k not in ("image", "gt")}, ensure_ascii=False, indent=2))
        lock[pid] = {"page.jpg": sha256(dst / "page.jpg"), "gt_raw.txt": sha256(dst / "gt_raw.txt")}
    (out / "corpus.lock.json").write_text(json.dumps(lock, indent=2))
    print(f"seeded {len(lock)} pages into {out}")

if __name__ == "__main__":
    main()

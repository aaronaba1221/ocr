#!/usr/bin/env bash
# Stages the BIG androidTest assets (not in git) from the benchmark data and the PDF bench, for scripts/run-device-tests.sh (OCR_TEST_ASSETS).
#   bench/pNN/{page.jpg,gt.txt}      12 public-domain Wikisource/Commons pages (/workspace/ocr-bench/data)
#   tessdata-extra/{fra,ita,lat}     tessdata_fast side-load models used by the desktop benchmark for p09-p11
#   pdf/constitution-excerpt.pdf     3 pages (index 4-6) of the GPO US Constitution (public domain) + desktop PDFium text (JSON)
# Usage: scripts/prepare-device-assets.sh [OUT_DIR]   (default /workspace/ocr-device-assets; prints the dir)
set -euo pipefail
OUT="${1:-/workspace/ocr-device-assets}"
BENCH="${OCR_BENCH:-/workspace/ocr-bench}"
PDFB="${PDF_BENCH:-/workspace/pdf-bench}"
mkdir -p "$OUT"/{bench,pdf,tessdata-extra}
for d in "$BENCH"/data/pages/p*; do id=$(basename "$d"); mkdir -p "$OUT/bench/$id"; cp "$d/page.jpg" "$d/gt.txt" "$OUT/bench/$id/"; done
for l in fra ita lat; do cp "$BENCH/tessdata/fast/$l.traineddata" "$OUT/tessdata-extra/"; done
"$PDFB/venv/bin/python3" - "$PDFB/corpus/constitution.pdf" "$OUT/pdf" <<'PY'
import sys, json, pymupdf, pypdfium2 as p
src, out = sys.argv[1], sys.argv[2]
d = pymupdf.open(src); x = pymupdf.open(); x.insert_pdf(d, from_page=4, to_page=6)
x.save(f"{out}/constitution-excerpt.pdf", garbage=4, deflate=True)
doc = p.PdfDocument(f"{out}/constitution-excerpt.pdf")
json.dump([doc[i].get_textpage().get_text_range() for i in range(len(doc))], open(f"{out}/constitution-excerpt.pdfium-desktop.json", "w"), ensure_ascii=True)
PY
echo "$OUT"

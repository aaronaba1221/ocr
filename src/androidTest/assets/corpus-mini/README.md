Empty on purpose. Populate with `python3 corpus-tools/seed_from_bench.py --out <dir>` and copy 6-8 REVIEWED pages here
(page.jpg + gt.json each). Pages whose gt.json has "reviewed": false are skipped by the harness. See ../../../../CORPUS.md.

Public-domain scans only (no private phone photos). Photo-like extras, if needed, come from
`corpus-tools/degrade_scan.py` and must stay labeled `degradation.synthetic = true`.

Thresholds in thresholds.json are PROVISIONAL (derived from the Tesseract-fast numbers in
/workspace/ocr-bench/results/metrics.csv, about 1.5-2x the benchmark value; ML Kit has not been
measured). Official calibration unit: Samsung Galaxy S22. Change "status" to "calibrated" only after
an S22 device run. Do not invent S22 timings.

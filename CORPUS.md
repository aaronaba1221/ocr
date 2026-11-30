# OCR test corpus plan

Status: **plan + seeding tool + synthetic-degradation tool + harness skeletons; the corpus itself is not built** (v0 seed = the 12 benchmark pages with *unreviewed*
skeleton ground truth). Nothing here has been run on a device. **Reference device** for every timing, memory and threshold number: **Samsung Galaxy S22** (see §7).

## 1. Goals
1. Calibrate the shipped router's ML Kit confidence gate (`mlKitMinMeanConfidence`, starting value 0.80) and measure ML Kit vs Tesseract speed on a Galaxy S22. The default engine is already Tesseract (`EVIDENCE_ORDER`); ML Kit is only a single-column fast path (DESIGN.md §3.1). The corpus is not being used to reopen that decision unless a later S22 run contradicts it.
2. Catch regressions in layout heuristics (reading order, paragraphs, roles, de-hyphenation) and in `OcrPageRouter`.
3. Calibrate the PDF text-layer assessor and the "low confidence -> preprocess" gate.
The benchmark's own caveat applies: **one page per category** means differences of a few tenths of a percent are noise. Targets below are sized to get >= 8 pages per category in v2.

## 2. Categories and sizes
| Category | Why | v0 (benchmark) | v1 (about 60) | v2 (>= 120) |
|---|---|---|---|---|
| clean | baseline | p01 | 8 | 15 |
| multi-column | the benchmark's decisive failure; include 3+ column, column rules, spanning titles, mid-page layout changes | p04, p05, p06 | 10 | 20 |
| footnotes / running heads / page numbers / margin numerals | role classifier, speakable text | p02, p03 (p10 for margin numerals) | 10 | 20 |
| skewed | deskew; prefer real PD scans, else labeled synthetics | p12 (synthetic, 2.5 deg, of p01) | 6 (aim for >= 3 *real* PD scans; fill the rest with labeled synthetics) | 12 |
| curved / photo of a book | dewarp decision; same rule (real PD first) | none | 6 | 12 |
| low-light / low-contrast / show-through | preprocessing gate | p07, p08 | 8 | 15 |
| non-Latin / accented (fr, it, la with macrons; devanagari, CJK for the optional ML Kit scripts; Cyrillic/Greek/Arabic for fallback routing) | script routing, diacritics | p09, p10, p11 | 12 | 26 |
| PDFs for the text-layer assessor (born-digital, scan without text, scan with OCR junk, mixed, watermark-only) | assessor thresholds | none | 25 PDFs | 40 PDFs |

## 3. Sources and licences
Public-domain scans only. The owner will **not** supply phone-photographed pages, so there is no private photo set.

* Scans: Wikimedia Commons / Wikisource page scans (public domain per Commons metadata; the benchmark recorded revision ids in `data/manifest.json`), Internet Archive public-domain books, Project Gutenberg proofread public-domain books. Confirm the *file* licence (Commons `LicenseShortName`, IA `rights` / year) before adding a page; do not assume a collection is uniformly PD.
* Ground-truth text: Wikisource proofread text is **CC BY-SA 4.0** for editors' contributions (policy page snippet only, full page not opened): attribute, share-alike, **keep out of the shipped app**; fixtures only. Internet Archive / Gutenberg transcriptions: record the edition's own licence in `meta.json`.
* **Photo-like categories (skew, curvature, low light), in this order:**
  1. Real PD scans that already have the artefact. Starting points (not yet collected; licences to re-check per file):
     * Low-contrast / show-through: already in the seed (p07 sepia, p08 bleed), look for more of the same IA / Wikisource volumes.
     * Skew: the benchmark's projection-profile check on ~36 Wikisource pages found a maximum *real* skew of about 0.75° (REPORT.md honesty notes) — most library scans are deskewed. Prefer Internet Archive *camera-captured* / unbound-book scans over Wikisource derivatives, and keep any page whose measured skew is >= 1°. p12 stays in the set as a labeled synthetic (2.5° of p01).
     * Curvature / gutter curl: Internet Archive book-scanner captures (page curl toward the gutter) of PD works; look at camera-in-cradle collections rather than flatbed or already-cropped Commons thumbs. None are in v0.
  2. If a real PD example cannot be found, apply a **clearly labeled synthetic degradation** of a PD scan with `corpus-tools/degrade_scan.py` (kinds: `skew`, `low-light`, `blur`, `curve`). `meta.json` records `degradation.synthetic = true`, kind, params and seed. The derived page keeps the parent's GT text and licence.
* Synthetic pages are reported in a **separate "synthetic" slice** and must never be mixed into real-scan category averages (a synthetic-skew CER is not a deskew-on-real-scans CER).
* Not allowed: scans of in-copyright books, user documents, unpublished phone photos.

## 4. Storage layout
```
corpus/                       (not in the app repo; Git LFS or a bucket; corpus.lock.json is in git)
  corpus.lock.json            sha256 of every page.jpg and gt_raw.txt  (written by corpus-tools/seed_from_bench.py)
  <id>/page.jpg               input as OCRed (seed pages are Commons thumbs, long side <= 1920 px; keep IA/full-res pages at native size)
  <id>/gt.json                structured ground truth, see below
  <id>/gt_raw.txt             transcription as published (contains headers and page numbers; NOT speakable)
  <id>/meta.json              source, licence, revision id, notes; for synthetics, degradation.{synthetic,kind,params,seed,parent}
```
Synthetic ids are `<parent>-syn-<kind>-<tag>` (example: `p01-syn-skew-2p5`). `degrade_scan.py` writes that layout.
`gt.json`:
```json
{ "id": "p04", "category": "multi-column", "language": "en", "columns": 2, "reviewed": true,
  "paragraphs": [ {"id": "q0", "role": "HEADER",  "text": "HOWE"},
                  {"id": "q1", "role": "BODY",    "text": "Magnanime of 74 guns, which ..."} ] }
```
List order = correct reading order (columns concatenated, left first). Roles use `BlockRole`; speakable = HEADING, BODY, CAPTION. The harness scores **only speakable paragraphs**, because the benchmark's GT includes running heads and page numbers, which the pipeline is meant to drop (so benchmark CER/WER are not directly comparable to harness CER/WER on those pages: compare `gt_raw.txt` metrics to benchmark numbers, `gt.json` metrics to harness numbers).
`reviewed: false` skeletons (all roles BODY, paragraphs split on blank lines) are produced by `corpus-tools/seed_from_bench.py`; a human must fix roles/paragraphs before they count.
The mini set (6-8 reviewed pages, <= 15 MB) is copied into `src/androidTest/assets/corpus-mini/` (plus `thresholds.json`); the full corpus is pushed to the device with `adb push` into the app's external files dir (not wired: UNVERIFIED path handling).

## 5. Metrics (`eval/OcrMetrics.kt`, JVM-tested incl. parity with the benchmark)
* **CER, WER** with the benchmark's *strict* and *lenient* normalization (`tools/score.py`: NFC, soft hyphen removal, line-end hyphen join, whitespace collapse; lenient adds NFKC, quote/dash fold, casefold, macron/breve strip). **Parity test:** `OcrMetricsTest.benchParity` recomputes CER/WER strict+lenient and bag-F1 for all 12 Tesseract-fast pages from the saved outputs and matches `results/metrics.csv` (tolerances 0.002-0.004). Two parity bugs were found and fixed on the way: Java `\s` is ASCII-only (Python's is Unicode: fixed with `(?U)`), and bag-F1 must be computed on lenient text.
* **Bag-of-words F1** (order-insensitive) to separate recognition from ordering.
* **Reading-order accuracy** (new) = LCS(refWords, hypWords) / |bag intersection|: 1.0 = all recognized words in reference order; two columns swapped = 0.5 (unit test). Capped at 4000 words per page (O(n*m) table).
* **Paragraph-boundary F1** (new): boundaries of reference paragraphs mapped through the LCS alignment vs hypothesis boundaries. Unit-tested on a joined-paragraph case; **not yet validated against real pages**.
* Per-page time (ms) and device model are logged by the instrumented harness, plus peak RSS (not implemented).

## 6. Provisional pass thresholds
Derived from the Tesseract-fast numbers in `results/metrics.csv` (lenient CER / WER: clean 0.2 / 1.0 %; footnotes 0.5-0.8 / 3.2-4.0; two-column 0.8-1.0 / 4.4-8.3 (p06 9.1 / 17.7 formulas); low-light 0.9-1.6 / 4.2-12.9; accented 1.0 / 5.9 (fr), 6.7 / 32.1 (la, margin numbers not in GT), 8.5 / 19.7 (it verse)); thresholds are about 1.5-2x those, rounded. Reading-order and paragraph-F1 thresholds are **guesses** (no baseline exists).
| Category | max CER lenient | max WER lenient | min reading order | min paragraph F1 |
|---|---|---|---|---|
| clean | 1 % | 3 % | 0.97 | 0.80 |
| footnotes | 2 % | 7 % | 0.95 | 0.80 |
| multi-column | 3 % | 10 % | 0.95 | 0.75 |
| low-light | 3 % | 15 % | 0.95 | 0.75 |
| skewed | 2 % | 7 % | 0.95 | 0.75 |
| non-Latin / accented | 10 % | 35 % | 0.90 | 0.70 |
Machine-readable copy: `src/androidTest/assets/corpus-mini/thresholds.json` with `"status": "provisional"` (misses only print). Switch to `"calibrated"` after the first device run sets real baselines. Known issue to fix first: p06 (formulas) and p10 (margin numerals) need their own GT treatment before they can be pass/fail.
The harness also reports a pairwise comparison (ML Kit vs Tesseract-fast vs PP-OCR) per category, and a router-path breakdown (fast-path accepted / low-confidence fallback / multi-column Tesseract / resolver-forced Tesseract). Those numbers calibrate the confidence gate and the S22 timings; they do not by themselves change the shipped default (Tesseract first).

## 7. Harness outline
* **JVM (`src/test`, runs in CI without a device):** layout/resolver/roles/text map/assessor/metrics/cache/pre-split/merge/router, plus `benchParity` and the p04-p06 pre-split pins. Those bench tests run only when a bench tree is configured via `OCR_BENCH_DIR`, Gradle `-Pocr.benchDir`, or `-Docr.bench.dir`; they are skipped (JUnit Assumption) when it is unset or the path is missing, so CI and F-Droid do not depend on `/workspace/ocr-bench`.
* **Instrumented (`src/androidTest`, compile-checked only, never run).** Official timing and threshold-calibration unit: **Samsung Galaxy S22**. Every CSV row must log `Build.MODEL`, `Build.HARDWARE` (and BOARD/SOC when present), so an S22 run is distinguishable from any other device used as a sanity check. No on-device numbers exist yet; do not invent them.
  * `OcrCorpusInstrumentedTest.mlKitOnMiniCorpus`: engine -> `PageAssembler` -> `OcrTextMapBuilder` -> `OcrMetrics`, CSV report to `getExternalFilesDir("ocr-report")`, thresholds from the JSON.
  * `OcrCorpusInstrumentedTest.mlKitWithPreSplitOnTwoColumnPages`: reading order with and without the pre-split (diagnostic only; multi-column pages are not routed to ML Kit in the shipped policy).
  * `OcrCorpusInstrumentedTest.shippedRouterOnMiniCorpus` (to be added when Tesseract4Android is implemented): run `OcrPageRouter` on the mini set; record the path taken and timings on the S22.
  * `MlKitContractInstrumentedTest`: coordinate space, confidence range, rotation hint, blank page, cancellation, close/reinit, script refusal. Each pins an assumption listed as UNVERIFIED in the engine source.
  * `PdfDocumentSpikeInstrumentedTest`: facts for the searchable-PDF decision (DESIGN.md 2.8).
* **Not written yet:** a Tesseract4Android harness (stub engine), a PP-OCR harness, the shipped-router instrumented test above, an `adb`-driven runner that collects the CSV, the text-layer assessor PDF set runner, EPUB/PDF export validators (EPUBCheck, viewer selection test). The synthetic degradation **generator** exists (`corpus-tools/degrade_scan.py`); a corpus of degraded pages has not been produced.

## 8. Process
1. `python3 corpus-tools/seed_from_bench.py --out corpus` (read-only on the benchmark).
2. Review each `gt.json` (roles, paragraph breaks) -> `reviewed: true`; add 6-8 to `corpus-mini`.
3. Search Commons / Wikisource / Internet Archive for real PD examples of skew (>= 1°), gutter curl and low light; record licence and source in `meta.json`. Where a real example cannot be found, `python3 corpus-tools/degrade_scan.py --src corpus/p01 --out corpus --kind skew --degrees 2.5` (and the other kinds). Keep synthetics in a separate slice.
4. Run the JVM tests in CI. Run the instrumented harness on a **Samsung Galaxy S22** as the official timing/threshold run; a second, lower-end device may be used as a sanity check but does not set the thresholds. Record model, SoC and every CSV in `results/`.
5. Calibrate `mlKitMinMeanConfidence`, review/preprocessing gates and category thresholds from the S22 run, flip `status` to `"calibrated"`, wire into CI (device farm choice not made).

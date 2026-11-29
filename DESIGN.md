# `:ocr` module design

Owner: Lens (OCR / documents). Date of all external checks: 2026-11-27 (America/New_York). Status legend used throughout:
**VERIFIED** = read from a primary source or compiled/run on the box this session; **UNVERIFIED** = assumption, needs a device or a source
that could not be read. Read `README.md` first for the file index and for what was and was not compiled.

Purpose: turn scanned or text-less documents into **speakable text with stable positions** for the cloned-voice read-aloud, and export
EPUB 3 / searchable PDF. Reading order and paragraph structure matter more than visual fidelity.

Evidence base: the engine benchmark in `/workspace/ocr-bench` (REPORT.md, `OcrEngine.kt`, `licenses/LICENSE_AUDIT.md`). Its key lessons
shaped this design:

1. **Reading order, not recognition, was the decisive difference.** PP-OCR (ONNX) recognized words well but alternated lines between
   columns on the three two-column pages (about 74-77 % CER, bag-of-words F1 about 94 %). Tesseract kept column order. A gutter-aware crop
   pre-split fixed p04/p05 (1.3 / 1.6 % CER) but **missed p06**. A line-level XY-cut over PP-OCR boxes did not help because the boxes
   already span the gutter. => the pipeline never trusts engine line order, and has an image-level pre-split *and* a line-level resolver.
2. **ML Kit was not benchmarked** (needs Android). The shipped default is therefore Tesseract-first (`EVIDENCE_ORDER`), with ML Kit
   only as a single-column fast path that falls back to Tesseract (section 3.1). The corpus harness on a Samsung Galaxy S22 is what
   will calibrate the confidence gate and the phone timings; it does not reopen the default-engine decision unless a later measurement
   contradicts it.
3. **Licence (changed 2026-11-27): the app is GPL-3.0-or-later** (working assumption) and ships in two flavors:
   `play` (Google Play; ML Kit allowed under a GPLv3 section 7 additional permission, finalized 2026-11-29, in
   `docs/GPL_EXCEPTION.md`) and `free` (F-Droid; no Google SDKs, Tesseract is the full OCR path). Third-party
   GPL/AGPL code (MuPDF, Ghostscript, iText, DjVuLibre) can never be in `play` (it cannot be combined with
   proprietary ML Kit and our permission cannot cover it); at most `free`. Details: `LICENSES.md` sections 0, E, F.
   epublib's licence is unverified.
4. **PDF engine:** PdfiumAndroid **2.0.3 stable** in `play` only (`playImplementation`; `PdfiumTextProbe` in `src/play`). The `free` flavor uses the platform `PdfRenderer` / `PdfRendererPreV` text APIs and, on older devices, reports no text layer so the page is OCRed (`NoEmbeddedTextProbe`). No Maven PDFium in `free` (`LICENSES.md` §F.4, implemented 2026-11-27). MuPDF evaluated and not adopted (`docs/PDF_ENGINE_COMPARISON.md`, `docs/PDFIUM_VERSION_DECISION.md`).
5. **Contributors:** DCO, no CLA (`CONTRIBUTING.md`); the user is currently the sole copyright holder (as reported by Jojo, unverified).

---

## 1. Data model and contracts

### 1.1 Hierarchy

`OcrPage > OcrBlock > OcrParagraph > OcrLine > OcrWord` (`OcrDocumentModel.kt`). Every level carries an `OcrBox(px, norm)`: pixel rectangle
in the *upright* image that was OCRed (origin top-left, `right`/`bottom` exclusive) and the same rectangle normalized to 0..1.
Pixel boxes are the truth; normalized boxes exist so pages can be re-rendered at another DPI.

| Field (selection) | Where | Notes |
|---|---|---|
| `confidence: Float?` 0..1 or null | word, line | null = engine gave none. ML Kit's 0 is mapped to null (UNVERIFIED semantics, device test `MlKitContractInstrumentedTest`). |
| `language` (BCP-47) | word, line, page | engine-reported or request hint |
| `readingOrder` | block | 0-based, assigned by `ReadingOrderResolver`, not by the engine |
| `role: BlockRole` | block | BODY, HEADING, HEADER, FOOTER, PAGE_NUMBER, FOOTNOTE, CAPTION, OTHER (HEADING and OTHER are additions to the six requested roles: headings need a different pause, OTHER = margin numerals / unclassified fragments) |
| `roleConfidence` | block | heuristic score, not a probability |
| `columnIndex` | block | null for spanning blocks |
| `paragraphs[].continuesPrevious` | paragraph | true when the paragraph continues one that ended in the previous block/column/page (`ParagraphJoiner`) |
| `engine: EngineInfo(id, version, variant)` | page | e.g. `mlkit-v2`, `16.0.1`, `latin`. Version comes from build config, never hand-typed |
| `preprocessing: PreprocessingParams` | page | what was applied to the pixels the engine saw |
| `quality: PageQuality` | page | mean confidence, low-confidence fraction, counts, column count, median angle, `needsReview` |
| `synthesized` | word | true when the engine gave no words and `PageAssembler` split the line text (box widths interpolated) |

`OcrPage.validate()` returns violations (boxes outside the image, empty text, duplicate ids, word order); the assembler test and the
corpus harness require an empty list. IDs: block `p{page}-b{order}`, paragraph `p{page}-b{order}-q{index}`.

### 1.2 Engine contract and deviations from the benchmark draft

`OcrEngine.kt` keeps the benchmark draft's names and shapes (`OcrEngine`, `OcrRequest`, `OcrCapabilities`, `OcrProgress`, `OcrImage`,
`OcrException`, `OcrPageResult`, `PageSegmentation`, `OcrSpeedHint`, `OcrLanguage`). Deviations (each reflected in the file header):

1. Engine-level types are renamed **`RawBlock` / `RawLine` / `RawWord`** (draft: `OcrBlock` / `OcrLine` / `OcrWord`) because the persisted
   document model needs the names `OcrBlock` / `OcrLine` / `OcrWord` and must carry roles, ids and normalized boxes. Raw types are
   never persisted.
2. `OcrQuad` is `List<OcrPoint>` (exactly 4), not two `FloatArray`s: data-class `equals` on arrays is identity based, which breaks tests and cache comparison.
3. `OcrEngineRouter` is replaced by **`OcrEngineRegistry`** (+ `OcrEnginePolicy`): same ordering idea, plus a result-quality gate
   (`acceptable`), propagation of `OutOfMemory` and `CancellationException` (the draft swallowed neither explicitly), and `closeAll()`.
4. `OcrPageResult.meanConfidence()` helper added.

`OcrImage` has `BitmapImage` and `FileImage` (draft has width/height hints as well: add them if an engine needs to avoid decoding; none does yet).

### 1.3 Text map: offsets usable by TTS and Readium

`OcrTextMapBuilder.build(pages, SpeechPolicy)` produces `OcrTextMap`:

* `text`: the speakable string. **Offsets are UTF-16 code-unit indices into this string, document-global.** Paragraphs are joined with
  `SpeechPolicy.paragraphSeparator` (`"\n\n"`), words within a paragraph with a single space (no space between CJK/no-space-script characters).
* `spans: List<TextSpan>` one per word (two *partial* spans when a hyphenated word was joined across a line break: both map to the same
  word index, so highlighting shows both halves). Each span has page index, block id, paragraph/line/word indices, `OcrBox`, role, confidence.
* `paragraphs: List<ParagraphRange>`: chain of paragraphs that `continuesPrevious` is one `ParagraphRange` with `sourceParagraphIds`.
* Queries: `spanAt(offset)`, `spansIn(start, end)`, `boxesIn(start, end)` (merged per-line `HighlightBox`es for highlighting on the page
  image), `paragraphAt(offset)`, `pageRanges`.
* `SpeechPolicy` defaults: roles = HEADING, BODY, CAPTION. Footnotes are **skipped in read-aloud by default** (`includeFootnotes = false`,
  `SpeechPolicy.readAloud()`); they stay on `OcrPage` and appear in the text view (`SpeechPolicy.textView()`). The user toggle is
  `SpeechPolicy.readAloud(includeFootnotes = true)`. Other non-spoken roles (HEADER, FOOTER, PAGE_NUMBER, OTHER) stay in the model.
  `dehyphenate = true`, `minWordConfidence = null`.

TTS sentence segmentation runs on `OcrTextMap.text` (a plain `String`), so sentence offsets are directly offsets into the map; each
sentence's highlight is `boxesIn(start, end)`.

**Readium locators** (Readium Kotlin toolkit 3.4.0 is the current release in Maven metadata; **the `Locator` field names below are from
memory of the 3.x API and were not checked here: UNVERIFIED**):
* EPUB produced by section 2.7: `Locator(href = <chapter resource>, locations = Locations(fragments = [paragraphId], progression = ...))` where
  `paragraphId` is exactly `OcrParagraph` id (`p{page}-b{n}-q{m}`) written as the `<p id>`. A TTS position inside a paragraph is a
  `Text.highlight` string plus the offset delta from `ParagraphRange.start`; no new coordinate system is needed.
* Original PDF opened through Readium's PDF navigator: use `Locations(position = pageIndex + 1)` (1-based; check) and keep the box list for the
  overlay; there is no paragraph fragment in a PDF.
* Mapping both ways lives in the reader module (not `:ocr`): `locatorFor(offset)` = `spanAt(offset)` -> ids; `offsetFor(locator)` =
  `paragraphs.first { it.paragraphId == fragment }.start`.

### 1.4 What the model deliberately does not represent
Tables, verse line structure, vertical CJK, text wrapped around figures, formulas (benchmark p06: formula spacing is noise in the GT too). See section 6.

---

## 2. Pipeline

```
SAF Uri ──► ImportedDocument(sha256, kind) ──► TextLayerAssessor (PDF only) ──► per-page render/decode
        ──► ColumnPreSplitter (page image) ─► OcrPageRouter
              MULTI  ─► Tesseract always
              SINGLE ─► ML Kit fast path ─► (low confidence or resolver columnCount>=2) ─► Tesseract
        ──► PageAssembler ─► quality gate ─┐
                                          ├─ low? ─► preprocess ─► same router again
        OcrPageStore (atomic JSON per page, keyed) ◄──┘
        ──► document pass: RunningHeaderDetector ─► re-assemble roles ─► OcrTextMap ─► TTS / EPUB / PDF
```

### 2.1 SAF import
App module (not `:ocr`): `ACTION_OPEN_DOCUMENT` -> persistable read permission (`takePersistableUriPermission`) -> stream the document into
app-private storage while computing SHA-256 once (`ContentHash.sha256(InputStream)`), so the cache key never depends on the Uri. Large
files are never loaded into memory; images are decoded with sampling (`BitmapPrep`, default long side cap 3300 px = about 300 DPI on Letter, heuristic).
ML Kit Document Scanner output (JPEG/PDF) enters the same way: a scan is just a document. Document Scanner needs Google Play services and
1.7 GB RAM (audit 2026-11-27): keep CameraX + gallery import as the fallback (project plan).

### 2.2 Detecting PDFs with no or junk text layer (`pdf/TextLayerAssessor.kt`, JVM-tested)
Per sampled page (evenly spaced, always first and last, default 12 pages): `PdfPageTextSample(index, text, widthPt, heightPt, largestImageCoverage)`.
Verdict per page, **NONE / JUNK / GOOD**:
* NONE: fewer than 25 non-space characters, or a full-page image (>= 80 % coverage) with fewer than 150 characters (a "scanned with ..." watermark).
* JUNK: letter ratio < 0.5, bad-character ratio > 0.03 (U+FFFD, private-use, controls), stray single-letter token ratio > 0.35 (glyph-by-glyph kerning
  "T h e"), or vowel-less token ratio > 0.40 (broken font mapping). Token statistics need >= 20 tokens.
* Document verdict: HAS_TEXT / SCANNED_NO_TEXT / SCANNED_JUNK_TEXT / MIXED (decides per page which pages are OCRed). A text book with a few plates stays HAS_TEXT (test).
**All thresholds are starting values, UNVERIFIED on real files**; CORPUS.md asks for a labelled PDF set (about 40 PDFs) to calibrate them.

`PdfTextProbe` supplies the samples. `PdfTextApi.availability` is the flavor-agnostic platform gate (still names PDFIUM as the fallback; JVM-tested). `PdfTextProbeFactory.kind` / `PdfTextApi.resolved` is what this artifact actually opens:
* **API 35+:** `PdfRendererTextProbe` — `PdfRenderer.Page.getTextContents()` (API reference, 2026-11-27). Page width/height are in points (1/72"). Both flavors.
* **API 31–34 with S Extensions >= 13:** `PdfRendererPreVTextProbe` — same `getTextContents()` on `PdfRendererPreV`. S extensions start at API 31; **API 30 does not get this backport** (an earlier "API 30–34" note was wrong). Both flavors.
* **Otherwise (API 26–30, or 31–34 without the extension):**
  * `play`: `PdfiumTextProbe` — `io.legere:pdfiumandroid:2.0.3` (Apache-2.0 POM, stable, `playImplementation`; API names read from the AAR on 2026-11-27; on-device behaviour UNVERIFIED).
  * `free`: `NoEmbeddedTextProbe` — platform `PdfRenderer` for page count and size, empty text, so the assessor returns NONE and the page is OCRed.
* If the probe fails to open: `PdfTextLayerGate.ocrAll` (OCR every page). GOOD pages use the embedded text; NONE/JUNK pages are OCRed (`PdfTextLayerGate`).
* `PdfPageImageContent` currently exposes only alt text, not bounds, so `imageCoverage` is left null (watermark heuristic does not fire).
* Page *rendering* for OCR still uses `PdfRenderer` (bitmap) on every API level, at 300 DPI, capped by `maxLongSidePx`.
* **Embedded text keeps the PDF's content-stream order.** Desktop proxy benchmark (`docs/PDF_ENGINE_COMPARISON.md` §3):
  both MuPDF and PDFium return content order; re-sorting OCR-layer PDFs with `ReadingOrderResolver` raised CER from
  ~2-10 % to 73-117 %. Run the resolver only on our own OCR output, or on embedded text only after the column
  detector is confident (not built).
* Shared cleaner `PdfEmbeddedText.clean` (applied by `PdfPageTextMapper`, both flavors): U+FFFE (PDFium's line-end hyphen marker) maps to U+00AD; a plain `-` + newline from platform `PdfRenderer` / `PdfRendererPreV` is replaced with U+00AD only when the next character is a lowercase letter ("Presi-\ndent" -> soft hyphen; "Anglo-\nSaxon" is left alone). `PdfiumText.clean` (play) delegates to the same function. Play-flavor U+FFFE from PdfiumAndroid on a device is still UNVERIFIED.
Images/DjVu: DjVuLibre is GPL-2.0-or-later (libdjvu headers; not every file checked). Compatible with our GPL-3.0-or-later, but it
cannot be in `play` (ML Kit). DjVu support is therefore `free`-only or not at all; not built.

### 2.3 Preprocessing only when confidence is low
First pass is the raw (rotated upright, downscaled) page. Second pass only when `PageQuality` says so (mean confidence < 0.80 or > 15 % of
characters < 0.5, both UNVERIFIED defaults; ML Kit confidence calibration is unknown so the thresholds must be set from the corpus per engine).
`PreprocessingParams.canonical()` is part of the cache key. Steps, cheapest first, all optional and independently recorded:

| Step | Implementation | Licence | Status |
|---|---|---|---|
| Deskew | Leptonica `Skew.findSkew` / `deskew` (in the Tesseract4Android AAR) | BSD-2-style (audit) | API names from javap of T4A 4.9.0 in the benchmark; not executed |
| Binarize / adaptive | Leptonica `Binarize.otsuAdaptiveThreshold`, `sauvolaBinarizeTiled`; background normalization `AdaptiveMap.backgroundNormMorph` | same | same |
| Denoise | Leptonica morphology, or OpenCV `fastNlMeansDenoising` | OpenCV 5.1.0 Apache-2.0 (POM) | OpenCV is **optional**, not in the build |
| Dewarp (curved/photo) | **none in v1.** Options: UVDoc ONNX (licence and size UNVERIFIED), a port of page_dewarp (MIT algorithm, port is our code), Leptonica dewarp (needs our own JNI) | see left | decide after the curved-page corpus category exists |

Evidence note: the benchmark applied **no** preprocessing to any engine, so there is no measurement of what preprocessing buys; the only
preprocessing claim here is "run it on demand, record it, cache it". Binarizing before ML Kit may even hurt (UNVERIFIED).

### 2.4 Layout reconstruction (engine-independent)
All of this operates on `RawLine`s plus the page image; **engine block structure and order are treated as hints only**
(`PageAssembler` flattens engine blocks to lines).

1. **Image-level column pre-split** (`ColumnPreSplitter`, `PreSplitRecognizer`, `PreSplitMerge`): port of the benchmark's `colsplit.py`
   (Otsu ink map, text bands, running-head band, gutter = widest quiet run in the central window, optional column rule cut out, ink balance
   check). One engine call per crop, results merged with offsets. JVM test reproduces colsplit.py's crops **exactly** on benchmark p04 and p05 (identical pixel edges)
   and returns the whole page for the other ten pages. **It misses p06** (dense EB1911 two-column page with formulas/figure), exactly like the original.
   An occupancy-based rule was tried and rejected: no threshold separates p06 from single-column pages (scan in the `ColumnPreSplitter.kt` header). Mode per engine
   (`PreSplitMode`): PP-OCR **ALWAYS**, Tesseract **NEVER** (benchmark: column order kept). ML Kit is not the engine of record for pages the splitter marked multi-column
   (see 3.1), so its pre-split mode only matters if a caller bypasses `OcrPageRouter`. **Open weakness:** the splitter misses p06-like dense two-column pages (returns WHOLE_PAGE),
   so they enter the single-column fast path. Defence that *is* built: after ML Kit returns, `PageAssembler` / `ReadingOrderResolver` is consulted; if `columnCount >= 2` the page
   is re-run on Tesseract even when ML Kit's confidence is high (unit test `mlKitTwoColumnLinesFallBackEvenWhenConfident`). Residual risk: if the engine's boxes *span* the gutter,
   columnCount stays 1 and the page may remain on ML Kit. Further defences, not built: (a) detect the interleave signature after OCR and re-OCR the two halves; (b) a real layout model.
2. **`ReadingOrderResolver`** (line level, recursive XY-cut, column-first): cut order = edge cut (header/footer band or outer margin: at most 3 lines or
   in the outer 12 %), column cut (gutter >= 1 line height and >= 2 % of page width, >= 3 lines each side), row cut (gap >= 1.6 line heights; >= 2.2 = "big"), weak
   column-separating row cut (gap >= 0.5), leaf. Column before row because the benchmark showed row-first cuts interleave columns when paragraph gaps coincide
   across columns (unit test `twoColumnsWithCoincidentParagraphGapsStayColumnFirst`). Skew is handled by the median line angle; RTL flips column order (`rightToLeft`).
   Tested on synthetic pages only (single, two columns, spanning title, skew, margin numerals, RTL, empty).
3. **`ParagraphBuilder`**: new paragraph on gap > 0.8 median line height or > 1.8x the region's median gap, indent >= 1.5 char widths, or when the previous line ended short (< 6 char widths from the right edge).
4. **`RoleClassifier`**, priority PAGE_NUMBER > HEADER/FOOTER > OTHER > FOOTNOTE > CAPTION > HEADING > BODY. A **HEADER/FOOTER role requires document-level evidence**
   (`HeaderFooterModel` from `RunningHeaderDetector`: a normalized text key, page numbers stripped, seen in the top/bottom band on at least max(3, 20 % of pages) pages (max(2, 40 %) when the document has fewer than 8 pages), or a vertical position bin shared by at least max(3, 60 %) of pages) unless
   `singlePageHeaders = true`. Reason: a wrong role silently removes text from the audiobook, and the first body line of every page also sits at the same y. The positional signal additionally
   requires isolation from the body by at least one row height. PAGE_NUMBER (short numeral/roman in the top or bottom band or margin) is allowed without a document model. FOOTNOTE: lower half of the page, text height < 0.88 of body, and a leading marker (digits, * dagger, section, pilcrow) or directly after a footnote. The model keeps everything; only `SpeechPolicy` filters.
5. **`ParagraphJoiner`** merges across columns and pages when the previous paragraph does not end a sentence and the next one starts lowercase, or the previous ends with a hyphen; marks `continuesPrevious`.
6. **De-hyphenation** (`DeHyphenator`, applied when the text map is built, so the stored words stay raw): drop the hyphen if the next fragment starts lowercase; keep it for an uppercase next fragment (Anglo-Saxon)
   or lowercase fragments in a small prefix list (self, well, ill, half, ex, all, cross, vice, mid, quasi); soft hyphen (U+00AD) always dropped; next fragment starting with a digit/punctuation = no join. English-centric,
   no dictionary: wrong joins are possible; the rules are data (`DeHyphenationRules`) so other languages can override.
7. Quote normalization and the Italian "space after apostrophe" Tesseract artifact (benchmark note) are **not implemented**; they belong in the shared speakable-text rules (section 4).

### 2.5 Cache keyed by content hash + engine + version + preprocessing (`cache/OcrCacheKey.kt`)
Key = SHA-256 of the document bytes, page index, engine id, engine version, engine variant (script), sorted lowercase language hints,
`PreprocessingParams.canonical()`, `OcrSchema.PIPELINE_VERSION` (bump when layout/role/paragraph heuristics change, which invalidates assembled pages), schema version.
Layout: `<root>/<sha[0..2]>/<sha>/<configDigest16>/page-00003.json`. `FileOcrPageStore` writes to a temp file and renames atomically; a file that fails to decode or fails
`validate()` is deleted and treated as a miss; `completedPages()` makes jobs resumable.
Raw engine payloads (`OcrPageResult.raw`, sidecar `page-NNNNN.raw`) are **not stored** unless `FileOcrPageStore(storeRawEngineResults = true)` is passed, which the app may do only for a debug build (`BuildConfig.DEBUG`). A release `put` deletes any leftover sidecar. The assembled `OcrPage` JSON never includes the raw payload.

### 2.6 Per-page resumable WorkManager jobs (design only, not coded)
WorkManager 2.12.0 is the current stable per Google Maven metadata. The workers live in `:app`/`:library`, not `:ocr` (`:ocr` exposes pure `suspend` calls).
* Unique work name `ocr:<sha>:<configDigest>`, `ExistingWorkPolicy.KEEP`. One `CoroutineWorker` per *document run* that loops over pages `0 until n`, skipping `store.completedPages(key)`.
  Per page: render/decode -> `ColumnPreSplitter` / `PreSplitRecognizer.plan` -> `OcrPageRouter.recognize` (shipped policy) -> `store.put` (atomic) -> `setProgress(page, total)`. Pages are independent, so a killed process loses at most the current page.
* Cancellation: the loop checks `isStopped`/`ensureActive()`; ML Kit's `Task` cannot be cancelled, the engine discards the late result.
* Foreground: long documents need `setForeground(ForegroundInfo)`; the required foreground-service type and the time limits on Android 15+ for the chosen type were **not researched: UNVERIFIED**.
* Constraints: battery-not-low; no network constraint (bundled ML Kit and Tesseract are offline; the unbundled ML Kit model download is not used by default).
* Retry: `OcrException.OutOfMemory` -> retry the page once at 70 % `maxLongSidePx`, then fail the page (not the document) and mark `needsReview`; `EngineFailure` -> next engine in the registry; `ModelMissing` -> fail with a user-visible state.
* After the last page: document pass (`RunningHeaderDetector.detect(results)` over all pages) then re-assemble roles from the cached raw results... **this requires raw results** (see 2.5): until raw results are stored, header detection runs on the assembled pages' lines.
  (Open: store `OcrPageResult` JSON alongside the page file; about 2-3x disk per page.)
* Engine memory: `registry.closeAll()` when the queue goes idle (ML Kit recognizers hold native models; the engine re-creates them lazily).

### 2.7 EPUB 3 export (hand-rolled, no dependency)
`ZipOutputStream` + templates. Rules: first entry `mimetype` STORED (no compression, no extra field); `META-INF/container.xml`; `content.opf` (EPUB 3, `dc:language`, `dcterms:modified`);
`nav.xhtml` (page list as `epub:type="page-list"` from page numbers or scan indices); one XHTML per N pages. Body = **exactly the paragraphs of the `OcrTextMap`** (same text, same de-hyphenation) as
`<p id="p{page}-b{n}-q{m}">`; headings as `<h2>`, footnotes as `<aside epub:type="footnote">` (not spoken by default), headers/footers/page numbers omitted from the flow but kept in `ocr-pagemap.json`
(sidecar, not part of the EPUB spec) which maps paragraph id -> page index -> boxes so a reader can show the scan. Escape XML; NFC; no inline styles beyond a minimal stylesheet.
Why not a library: `epub4j` is Apache-2.0 (audit) but unneeded; `epublib` licence is unverified (no licence file detected; historically LGPL).
Validation: run EPUBCheck in CI on exported samples (EPUBCheck's own licence not audited: UNVERIFIED).

### 2.8 Searchable PDF export
Goal: original page image + invisible text layer in `OcrTextMap` order, so that search and selection work and screen readers get the text.
* **Not used:** MuPDF (AGPL-3.0-or-later), Ghostscript (AGPL-3.0+), iText 7 (AGPL/commercial). They are GPL-3-compatible now that the app is GPL, but they cannot ship in `play` next to ML Kit, and one exporter for both flavors is wanted. OpenPDF is `MPL-2.0 OR LGPL-2.1+` (choosing MPL is workable) but its Android compatibility (java.awt) is UNVERIFIED. Apache PDFBox is Apache-2.0 but its Android suitability is unverified and PdfBox-Android is stale (last push 2024-03-18); Tesseract's own PDF renderer is not exposed by Tesseract4Android (UNVERIFIED).
* **Spike first:** `PdfDocumentSpikeInstrumentedTest` draws text with alpha 255/1/0 into `android.graphics.pdf.PdfDocument` and prints which text operators exist. Known risk (hypothesis, not verified): Skia may drop fully transparent paints, and embedded fonts may be subsetted per call, bloating files.
* **Fallback plan (recommended if the spike is not clean):** a small pure-Kotlin PDF writer (about 300 lines): one JPEG XObject per page (`DCTDecode`, copy the JPEG bytes when the source is already JPEG), a content stream that draws the image then `BT /F1 <size> Tf 3 Tr <x> <y> Td <text> Tj ET` per line (render mode 3 = invisible), a non-embedded or minimal Type0 font with `ToUnicode` for non-Latin text, xref table. Word-level horizontal scaling (`Tz`) to match box widths. Needs a test with several viewers (pdf.js, Adobe, Android's own viewer) for selection order; **not started**.

---

## 2.9 English-only v1
`OcrLanguagePolicy.V1_ENGLISH_ONLY` is true. The router applies it before any engine call: empty hints become `en` + `Latn`; non-English hints are dropped (recorded on `RestrictedRequest.dropped`). A later version flips the flag. Tessdata and ML Kit optional scripts beyond Latin remain build-time options but are not selected by the default request.

## 3. Engines, registry and evidence

### 3.1 Registry, policy and shipped router
`OcrEngineRegistry(engines)`: ordered list; `pick`, `recognize(..., acceptable)` tries engines in order, skips those whose `canServe` is false, and returns the first acceptable
result (else the best by mean confidence x length). `OcrEnginePolicy` is configurable data. Named orders:

* `EVIDENCE_ORDER = [tesseract4android, mlkit-v2, ppocrv5-onnx]` — benchmark REPORT.md section 7, **and the shipped default** (`OcrEnginePolicy()`, `OcrEnginePolicy.SHIPPED`, `OcrEnginePolicy.PLAY`).
* `OcrEnginePolicy.FREE = [tesseract4android, ppocrv5-onnx]`, ML Kit fast path off — the `free` (F-Droid) flavor. `OcrEnginePolicy.forFlavor(DistributionFlavor)`.
* `FlavorEngineGuard.registryFor(flavor, engines)` builds the registry and, for `FREE`, rejects any engine that needs Google Play services, carries a `LicenseRef-Google*`/`LicenseRef-Proprietary` licence, or has id `mlkit-v2`. Each flavor's `src/<flavor>/.../flavor/FlavorOcr.kt` wires its engines (play: Tesseract + ML Kit; free: Tesseract + optional extras).
* `SPEC_ORDER` (alias `DEFAULT_ORDER`) = `[mlkit-v2, tesseract4android, ppocrv5-onnx]` — earlier product-spec order, selectable, not shipped.

Page-level routing is `OcrPageRouter` (JVM-tested in `OcrPageRouterTest`, 14 cases). Shipped rules (product decision 2026-11-27):

1. The caller runs `ColumnPreSplitter` / `PreSplitRecognizer.plan` on the page image and passes `PageColumnClass`.
2. **Multi-column** (left+right crops): **always Tesseract**. ML Kit is not called. If Tesseract cannot serve, the next non-ML-Kit engine is tried (PP-OCR, which must use its pre-split); ML Kit is last resort only.
3. **Single-column** (a single `WHOLE_PAGE` crop): ML Kit is a **fast path** when it `canServe`. The result is assembled; it is kept only if `quality.columnCount < 2` and it does not `needsReview` and (when a mean confidence is present) that mean is >= `mlKitMinMeanConfidence` (starting value **0.80**, same as the assembler review gate, **UNVERIFIED**, to be calibrated on a Samsung Galaxy S22). A **null** mean is not treated as low (ML Kit may omit scores). Otherwise the page is re-run on Tesseract and the ML Kit result is kept only as `rejectedFastPath`.
4. If ML Kit cannot serve or throws a recoverable `OcrException`, Tesseract is used directly. `OutOfMemory` and cancellation still propagate.
5. **No ML Kit registered (the `free` flavor):** every page goes to Tesseract with `RouteReason.TESSERACT_FULL_PATH`; on multi-column pages a non-Tesseract engine (PP-OCR) used because Tesseract cannot serve is labelled `FALLBACK_AFTER_TESSERACT`. Tested for both flavors (`OcrFlavorPolicyTest`, `FreeFlavorTest`, `PlayFlavorTest`).

The p06-class splitter miss is why step 3 inspects `columnCount` after ML Kit: separable two-column lines force a Tesseract re-run even at high confidence. Boxes that span the gutter remain a residual risk.

### 3.2 ML Kit (single-column fast path, not the default engine of record): `src/play/.../mlkit/` (`play` flavor only)
* **Bundled only:** `com.google.mlkit:text-recognition` **16.0.1**. Unbundled Play-services artifacts are not used (`MlKitOcrEngine` rejects `bundled = false`). (newest on Google Maven, lastUpdated 2024-08-07; script artifacts same). Unbundled Play-services line 19.0.2 (2026-10-26) is newer but needs Play services + model download: not default.
* One engine, one lazily created recognizer per script; `canServe` false for unsupported scripts (Cyrillic, Greek, Arabic, Hebrew, Thai...) so the registry falls back. Chinese/Devanagari/Japanese/Korean are opt-in via `ocr.mlkit.scripts` (each adds about 11 MB native code, measured for Latin: 11.1 MB arm64 uncompressed).
* Mapping: `Text.TextBlock/Line/Element/Symbol` -> `RawBlock/RawLine/RawWord`, quads from corner points, confidences from the element (fallback: mean of symbols; <= 0 -> null).
* **Rotation is applied by our `BitmapPrep`**, not by ML Kit's `rotationDegrees`, so geometry is always in upright-image pixels regardless of ML Kit's coordinate semantics under rotation (UNVERIFIED, so avoided).
* Cancellation: `Task` is awaited with `suspendCancellableCoroutine` (no play-services-coroutines dependency); on cancellation the late result is discarded and the bitmap is intentionally **not** recycled while ML Kit may still read it.
* `close()` is deferred while calls are in flight and idempotent; the engine re-creates recognizers lazily.
* Licence: proprietary (ML Kit APIs Terms of Service); data stays on-device but the SDK may contact Google for updates and sends usage metrics (audit section B). Flag for the product's privacy statement. Shipped only in `play` (`playImplementation`), under the GPLv3 section 7 permission (`docs/GPL_EXCEPTION.md`, finalized 2026-11-29); F-Droid forbids it. `BitmapPrep` moved to `image/` (shared).
* Unknown: accuracy, speed, memory, behaviour on 16 KB-page devices beyond the audit's ELF alignment check (arm64/x86_64 aligned at 0x4000), whether ML Kit's own block order is column-aware.

### 3.3 Tesseract4Android 4.9.0 (shipped default, mandatory on multi-column; the full path in `free`): `tesseract/` IMPLEMENTED
Apache-2.0 wrapper (4.9.0, 2025-06-11, wraps Tesseract 5.5.1 + Leptonica 1.85.0; upstream Tesseract is at 5.5.5, 2026-11-26). **Built from source** (decision 2026-11-27, F-Droid rejects prebuilt AARs and JitPack binaries) from the vendored, pruned copy of `third_party/Tesseract4Android` (tag 4.9.0, commit `15c534717b1cb58261b58d4e4c1200c7f81f668c`; `scripts/vendor-tesseract4android.sh`) by the Gradle module `:tesseract4android` (`native/tesseract4android`, NDK r27d, CMake 3.31.6, `-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON`), one build for both flavors. The earlier vendored AAR and its SHA-256 check are gone. Verified: native build for all four ABIs through Gradle/AGP 9.5.3, 16 KB alignment on 64-bit ABIs; not verified: F-Droid's build server, a device run (LICENSES.md section F).
* **Model:** English only. `tessdata_fast` `eng.traineddata` is bundled in `src/main/assets/tessdata/` (4,113,088 B, SHA-256 `7d4322bd…70b2`). `TessDataInstaller` copies it on first use to app storage via a `.part` file, verifies SHA-256, fsyncs, renames and writes a `.sha256` sidecar; mismatch -> `EngineFailure`, unknown language -> `ModelMissing`.
* **Settings = benchmark:** OEM 1 (LSTM only), **PSM 3** (auto) for `AUTO` and `MULTI_COLUMN`; 6/7/11 for single block / line / sparse.
* **Mapping (`TessResultMapper`):** `ResultIterator` at word level; block and line starts from `isAtBeginningOf`, boxes from `getBoundingRect` (scaled back from the downscaled bitmap), confidence 0..100 -> 0..1 (negative -> null); `readingOrderIndex` = Tesseract block order; `columnClass()` gives a MULTI hint when two blocks with >= 3 lines sit side by side, for `OcrPageRouter`.
* **Threading:** one `TessBaseAPI` per single-thread worker (`tesseract-N`), `maxInstances` (default 1) via a semaphore; an instance never leaves its thread.
* **Recognition start:** `recognizeWords()` calls `TessBaseAPI.getHOCRText(0)` and then reads word text, boxes and confidences from `ResultIterator`. In Tesseract4Android 4.9.0 only `nativeGetHOCRText` (`tessbaseapi.cpp`) installs an `ETEXT_DESC` cancel monitor; `nativeGetUTF8Text` calls `GetUTF8Text()` with no monitor, so `stop()` is a no-op on that path (emulator: 149 s of a 175 s page still ran after `stop()`, `docs/DEVICE_TEST_RESULTS.md`). `GetHOCRText(monitor, page)` in `hocrrenderer.cpp` calls `Recognize(monitor)` if needed and leaves `page_res_` populated, so the iterator is valid afterwards. The hOCR HTML string the JNI builds is dropped in Kotlin and is not parsed; a native entry point that recognizes with a monitor but does not format hOCR is not in the wrapper (would need a submodule change).
* **Cancellation latency (honest limit):** `stop()` (JNI `nativeStop`) only sets `cancel_ocr`. The monitor callback is consulted once per word in `RecogAllWordsPassN` (`control.cpp`). `Recognize()` runs `FindLines()` **before** `recog_all_words` and does not pass the monitor into layout analysis, so a cancel during layout cannot abort until the first word. On an x86_64 emulator without KVM this did not abort within 12 s (`docs/DEVICE_TEST_RESULTS.md` §3). Whether `getHOCRText` + `stop()` aborts promptly on a Samsung Galaxy S22 is **UNVERIFIED**. `stop()` is the only `TessBaseAPI` method the engine calls off the worker thread (it only sets a flag).
* **Teardown:** on cancel or failure the worker is marked dead under the pool lock (and evicted if `giveBack` already parked it in idle). `destroy()` signals `stop()`, queues `recycle()` on the worker's single-thread executor (behind the native call), shuts the executor down (not `shutdownNow()`), and may wait up to `destroyTimeoutMs` (default 10 s). If the wait times out it **must not** call `recycle()` or touch the API from the caller thread; the worker recycles later. (ac6e1dd's timeout path recycled off-thread; an emulator stop test joined in 15.9 s and the next test crashed the process ~30 s later. Cause of the crash is not proven; this was the likely one.)
* **Per-page timeout:** optional `OcrRequest.pageTimeoutMs` (or the engine constructor default). When it fires, the engine calls `stop()`, drops the session via the worker as above, and throws `OcrException.EngineFailure` rather than waiting for a recognize that may not abort. No default cap is set (full pages can take minutes on a software-rendered emulator; an S22 bound is UNVERIFIED).
* **Native memory:** `clear()` and page/bitmap release on the worker thread before `recognize()` resumes the caller; `recycle()` only as a queued worker task, on close / cancel / page timeout; OOM -> `OutOfMemory`; other native errors -> `EngineFailure` and the worker is discarded. `close()` is idempotent with lazy re-init.
* **Tests:** the native layer is behind `TessBackend`/`TessSession`/`TessPage`; `FakeTess.kt` drives JVM tests in `TesseractOcrEngineTest` (including a latch-based test that a timed-out `destroy()` never recycles off the worker thread). The real `Tess4AndroidBackend` compiles against the source-built module (Gradle) and the 4.9.0 `classes.jar` (kotlinc). Emulator functional evidence is in `docs/DEVICE_TEST_RESULTS.md`; no S22 run yet.
Benchmark: best column handling and lowest cost; 0.9-4.0 s/page on a Xeon single thread. **Phone timing is UNKNOWN; do not treat those seconds as Galaxy S22 estimates.** The official timing unit is a Samsung Galaxy S22 (section 3.6).

### 3.4 PP-OCRv5 via ONNX Runtime (fallback 2): `paddle/` STUB
ORT 1.32.0 (MIT; AAR 59.3 MB all ABIs; arm64 `.so` 36.3 MB, 16 KB aligned per audit), PP-OCRv5 mobile weights Apache-2.0 per Hugging Face cards; the RapidOCR ONNX conversions' licences are UNVERIFIED (their MODEL_LICENSES file was a 404 capture). Our own det + rec + DB post-process pipeline (RapidOcrAndroidOnnx is stale: last release 2023).
Benchmark: best on single-column/diacritic-heavy pages, fails column order unless pre-split (see 2.4), 5-14 s/page on the Xeon (not an S22 figure). Not on the shipped default path; optional enhanced engine only.
**As a `free`-flavor option (brief evaluation, 2026-11-27):** licence-clean for F-Droid (ORT MIT on Maven Central, weights Apache-2.0; the RapidOCR conversions' licences remain UNVERIFIED, so convert the official Paddle models ourselves), and `FlavorEngineGuard` allows it. It does not replace Tesseract: without the pre-split it scored 74-77 % CER on two-column pages in the benchmark, it adds about 59 MB of AAR (36 MB arm64 `.so`), it is 5-14 s/page on the Xeon, and its engine is still a stub. Keep it optional (setting-selected) in both flavors.

### 3.5 Recommendation (now the shipped default)
Tesseract-fast is the default engine of record and is **mandatory on every page the column detector (or, after a fast path, the resolver) marks multi-column**. ML Kit is a single-column fast path with a Tesseract fallback on low confidence, review flags, failure, or a later multi-column verdict. PP-OCR remains an optional enhanced engine behind the pre-split, used only if a setting selects it or Tesseract cannot serve. The resolver is mandatory for every engine.

### 3.6 Reference device: Samsung Galaxy S22
All timing, memory-budget and threshold calibration is to be done on a **Samsung Galaxy S22** (`ReferenceDevice.NAME`). Public specifications only, **not OCR measurements** (no on-device run exists yet):

* Typical SKU RAM: 8 GB. The app process does not get this much; measure peak RSS on the unit.
* Regional SKUs are Snapdragon 8 Gen 1 or Exynos 2200 (both octa-core). Do not assume which one a given test unit has; the instrumented harness must log `Build.MODEL`, `Build.HARDWARE` / `BOARD` / `SOC`.
* Thread cap: `OcrRequest.maxThreads` stays **null** (engine default) until an S22 thermal/throughput test exists. Prefer the **single-thread** Tesseract4Android artifact over the OpenMP variant until that test decides otherwise (Tesseract OpenMP is multi-thread for one instance only).
* Long-side cap: the ML Kit engine heuristic of 3300 px (~300 DPI Letter) is a memory guard, not an S22 budget. Keep it until a memory measurement on the unit says otherwise.
* Do not quote the Xeon single-thread seconds from the benchmark as phone estimates.
* Official timing and threshold-calibration run: `OcrCorpusInstrumentedTest` on this device (CORPUS.md).

---

## 4. Shared speakable-text rules (with the Python render tool)
`SpeakableTextNormalizer` (`VERSION = 1`) is the shared module. `OcrTextMapBuilder` uses it for token cleaning (NFC, soft-hyphen strip, trim) and spacing; de-hyphenation stays in `DeHyphenator` but is applied through the same join rules. `OcrTextMap.normalizerVersion` records the version. Bump `VERSION` when any rule changes. The Python render tool should port this file and refuse to compare strings across versions.
The reader's sentence index and the cloned-voice render tool must see **the same string**. Rules to share: role filtering, paragraph separator `"\n\n"`, word joiner (space; none between no-space-script characters), de-hyphenation rules incl. prefix list,
soft-hyphen removal, NFC. Not yet included (to decide jointly): quote/dash normalization, ligature expansion (NFKC), abbreviation handling for TTS, number/Roman-numeral reading. Proposed format: `golden/*.json` pairs of page JSON and expected text, generated by
the Kotlin tests and consumed by a Python test; **not yet generated** (open question 8).

## 5. Build
`build.gradle.kts`, `gradle/libs.versions.toml`, `settings-snippet.gradle.kts`, `consumer-rules.pro`. Verified in a throw-away Gradle root on the box (2026-11-27), **not** in the app's real root project. AGP 9.5.3 (newest non-prerelease on Google Maven), built-in Kotlin (do not apply `kotlin.android`),
Kotlin plugin 2.4.21 for serialization. Flavor dimension `distribution`: `play` (ML Kit via `playImplementation`; optional scripts `playCompileOnly` unless selected in `gradle.properties` `ocr.mlkit.scripts=latin,devanagari`; `BuildConfig.MLKIT_VERSION`) and `free` (no Google SDKs). Source sets: `src/play`, `src/free`, `src/testPlay`, `src/testFree`, `src/androidTestPlay`.
Free-flavor check: `scripts/check-free-classpath.sh` (source scan, jar scan, and a Gradle mode over `free*RuntimeClasspath`/`CompileClasspath` with a positive control on the play graph; **passed 2026-11-27 with AGP 9.5.3**). JVM tests: `scripts/run-jvm-tests.sh both` (kotlinc + JUnit console) and, with the SDK, `scripts/gradle-verify.sh` (real Gradle/AGP: native build, compile incl. androidTest, 97/98 unit tests, free check). Never run: inside the real app root project, on a device.

## 6. Known limits
No vertical CJK; no tables (cells flatten into lines); verse is joined into paragraphs unless short-line heuristics trigger; no wrap-around figures; formulas are text noise; three or more columns are handled by the line-level resolver only (no image pre-split);
mixed one-column/two-column pages rely on the resolver; the pre-split misses dense two-column pages like p06; footnote markers in the body text are not linked to footnotes; the header detector needs repetition on at least 2-3 pages; right-to-left is supported only by a flag.

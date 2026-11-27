# PDF engine comparison: MuPDF vs PdfiumAndroid (text extraction + rendering)

Lens, 2026-11-27 (America/New_York). Not legal advice. Everything below was measured on the build box unless it is
marked **UNVERIFIED**. **Desktop numbers are a proxy, NOT Samsung Galaxy S22 numbers**: PyMuPDF 2.2 (MuPDF 1.28.6) and
pypdfium2 5.15.2 (PDFium 159.0.8149.0) on an 8-vCPU Intel Xeon, Python 3.13.5, single process. The Android artifacts wrap
the same C engines (fitz AAR = MuPDF **1.28.5**, one patch behind the desktop build; PdfiumAndroid ships its own PDFium
build whose version was not read), but JNI overhead, ARM codegen, thermal limits and Bitmap allocation are not measured.

## 1. Headline and recommendation

| | MuPDF | PDFium |
|---|---|---|
| Text CER, 29 real pages (mean / median, lenient) | **7.7 % / 1.1 %** | 8.0 % / 1.6 % |
| Bag-of-words F1 (order-insensitive), same pages | **0.974** | 0.950 |
| Pages where it had the lower CER (of 33, incl. synthetic) | **24** | 1 (8 ties) |
| Word boxes | **native** (`StructuredText` / `get_text("words")`), 1.3–4.0 ms/page | none: group per-char boxes yourself, 4.5–15 ms/page |
| Render 300 dpi, scanned pages (median) | **158 ms** | 257 ms |
| Render 300 dpi, born-digital (median) | **9 ms** | 19 ms |
| arm64-v8a native size (uncompressed / gzip -9) | 10.8 MB / 5.5 MB | 5.2 MB / 2.6 MB |
| Formats beyond PDF | EPUB, FB2, MOBI, XPS/OpenXPS, CBZ, SVG, images, HTML, DOCX/ODT (see §5) | PDF only |
| Licence | **AGPL-3.0-or-later** (or Artifex commercial) | Apache-2.0 binding, BSD-3 PDFium |
| Maturity of the Android artifact | official, Artifex Maven, tracks every MuPDF release | community binding; we use stable **2.0.3** (decision: `PDFIUM_VERSION_DECISION.md`); 3.0.4-alpha01 has identical natives |

**Recommendation: PdfiumAndroid in BOTH flavors now; MuPDF is not adopted.** MuPDF is technically better on every
measured axis, but the margin on text (CER 7.7 vs 8.0 %, median 1.1 vs 1.6 %) is small, and:

1. **MuPDF cannot ship in `play` at all** (except under a paid Artifex commercial licence). The `play` flavor links
   proprietary ML Kit under our GPLv3 section 7 additional permission; that permission can only be granted by *our*
   copyright holders and cannot cover Artifex's AGPL code. Artifex's own Android guide says an AGPL app "may not use any
   proprietary closed source libraries or components ... This includes ... Google Play Services"
   (https://mupdf.readthedocs.io/en/latest/guide/using-with-android.html, read 2026-11-27).
2. A `free`-only MuPDF means **two PDF code paths** (MuPDF in `free`, PDFium in `play`) with two sets of quirks (text
   order, hyphen markers, coordinate systems, crash surfaces, 16 KB packaging), two golden-test baselines and a doubled
   instrumented-test matrix, to buy a ~0.3-point CER gain.
3. F-Droid builds from source and only trusts prebuilt binaries from listed repos (Maven Central, Google Maven, Sonatype,
   JFrog, JitPack, Clojars; https://f-droid.org/docs/Inclusion_Policy/, read 2026-11-27). `maven.ghostscript.com` is not
   on that list, so a MuPDF `free` build would most likely need MuPDF compiled from source in the F-Droid recipe
   (UNVERIFIED with F-Droid maintainers).

**Option B (only if the all-format plan wants it):** MuPDF as a `free`-flavor-only engine for PDF + XPS + FB2 + MOBI, with
the costs above accepted explicitly by the user. The `play` flavor would still need PDFium plus separate FB2/MOBI/XPS
converters, so MuPDF does not remove any `play` work. A third route is an **Artifex commercial licence** (then MuPDF
could go in both flavors), price unknown (UNVERIFIED).

Things to fix whichever engine we keep (found by this benchmark, §3): keep the **content-stream order** for PDFs that
already have a text layer and do *not* re-sort them with our ReadingOrderResolver; map PDFium's **U+FFFE** hyphen
marker (done: `PdfiumText.clean`); PdfiumAndroid **2.0.3 stable** is now used (our code compiles unchanged against it; `PDFIUM_VERSION_DECISION.md`).

## 2. Packaging facts (measured 2026-11-27)

| | MuPDF `com.artifex.mupdf:fitz` | `io.legere:pdfiumandroid` |
|---|---|---|
| Current version | **1.28.5** (maven-metadata.xml `latest`/`release`, https://maven.ghostscript.com/com/artifex/mupdf/fitz/maven-metadata.xml; AAR Last-Modified 2026-09-25) | **3.0.4-alpha01** latest on Maven Central (2026-07-26); latest **stable 2.0.3** (GitHub release 2026-07-26) |
| Repository | `maven.ghostscript.com` (Artifex) | Maven Central |
| POM licence | GNU Affero GPL (POM); upstream COPYING/README: AGPL-3.0, "either version 3 ... or (at your option) any later version" | Apache-2.0 (POM; repo LICENSE is Apache-2.0 text, GitHub API says NOASSERTION) |
| AAR size | 21.6 MB (all four ABIs) | 0.41 MB binding + **9.8 MB `pdfiumandroid-core`** (natives) + api 45 KB + geokt + Guava runtime |
| arm64-v8a .so | `libmupdf_java.so` 10,840,392 B (gzip -9: 5,516,294) | `libpdfium.so` 4,738,808 + `libpdfiumandroid.so` 441,096 = 5,179,904 B (gzip: 2,611,650) |
| armeabi-v7a | 7,582,088 B | 3,399,516 B |
| x86 / x86_64 | 11,187,796 / 11,264,136 B | 4,776,632 / 4,802,008 B |
| 16 KB page alignment (ELF LOAD p_align via readelf) | arm64 **0x4000**, x86_64 **0x4000**; armeabi-v7a/x86 0x1000 | arm64 **0x4000**, x86_64 **0x4000**; armeabi-v7a/x86 0x1000 (upstream commit 2026-11-10 adds 16 K for 32-bit, unreleased) |
| Java API for text | `Page.toStructuredText(options)` → `StructuredText.getBlocks()` → `TextBlock{bbox, lines}` → `TextLine{bbox, dir, chars}` → `TextChar{c, quad, origin}`; `walk(StructuredTextWalker)`; `asJSON/asHTML/asText`; `search`, `highlight`, `copy`; options `preserve-ligatures`, `dehyphenate`, `segment`, `paragraph-break`, `accurate-bboxes`, `table-hunt` (javap on 1.28.5 classes.jar + https://mupdf.readthedocs.io/en/latest/reference/common/stext-options.html) | `PdfTextPage`: `textPageCountChars`, `textPageGetText`, `textPageGetCharBox`, `textPageCountRects`/`GetRect`/`GetBoundedText`, `textPageGetRectsForRanges`, `getFontSize`, `findStart` (javap on 3.0.4-alpha01). **No word or line API**; reading order = content stream |
| Maintenance | `mupdf-android-fitz` commits track every MuPDF release (1.28.3 → 1.28.5, Aug–Sep 2026) | 105 stars, 7 open issues, last push 2026-11-10; #55 `strtof_l` crash on API < 26 (our minSdk 26 is safe); #54 asks for third-party licence provenance |

Play's 16 KB requirement concerns 64-bit libraries; both are compliant on arm64-v8a/x86_64. APK impact on an arm64
split: about **+5.7 MB** uncompressed native code for MuPDF relative to PDFium (native libs are stored uncompressed
when `useLegacyPackaging` is off; download size roughly the gzip figures). Readium's own PDF adapter is a separate
question for the reader module.

## 3. Text extraction benchmark (desktop proxy)

Scripts: `/workspace/pdf-bench/tools/bench_text.py`, `export_lines.py`, `score_extra.py`, `summarize.py`;
raw rows `results/text_metrics.csv`, outputs `results/text_outputs/<variant>/<page>.txt`. Normalisation and metrics are
the OCR benchmark's own (`/workspace/ocr-bench/tools/score.py`, imported read-only): lenient CER/WER (NFC + NFKC +
soft-hyphen removal + line-end de-hyphenation + quote/dash fold + casefold) and order-insensitive bag-of-words F1.

### Corpus (all public domain sources; references are independent of the PDFs' text layers)

| Set | Pages | PDF | Reference |
|---|---|---|---|
| scan + OCR layer, 2-col | 7 | Internet Archive `dictionaryofnati28stepuoft.pdf` (DNB vol. 28, NOT_IN_COPYRIGHT) | Wikisource proofread pages (quality 4), `Page:Dictionary_of_National_Biography_volume_28.djvu/100-105, 200`; PDF page found by word-bag match (0.911–0.953) |
| scan + OCR layer, 1-col | 6 | IA `popularsciencemo01newy.pdf` (PSM vol. 1, 1872) | Wikisource `Popular_Science_Monthly_Volume_1.djvu/100-105` (Q4); match 0.928–0.985 |
| scan + OCR layer, 2-col dense | 6 | IA `encyclopaediabri01chisrich.pdf` (EB1911 vol. 1) | Wikisource `EB1911_-_Volume_01.djvu/90-95` (Q4); match 0.946–0.984 |
| born-digital, 1-col + footnotes | 10 | GPO `CDOC-110hdoc50.pdf` (US Constitution, House Doc 110-50, US government work) | GPO's own HTML text of the same document; each page aligned to its best-matching span; GPO slug lines removed from both engines' output |
| **SYNTHETIC** born-digital 2-col, hyphenated | 3 | Chrome headless print of the PSM text in 2 CSS columns, Crimson Text, pyphen soft hyphens | exact source text |
| **SYNTHETIC** ligature codepoints | 1 | PyMuPDF-written page whose text uses U+FB01/U+FB02 glyphs | exact text |

The IA "Text PDF" layers are ABBYY OCR (invisible text). So the scanned-set CER measures **how each engine reads an
existing OCR text layer**, not OCR quality.

### Results (mean lenient CER / mean bag-F1 per set)

| Variant | scan 2-col (7) | scan 1-col (6) | scan 2-col dense (6) | born-digital 1-col (10) | SYNTH 2-col (3) | SYNTH ligatures (1) |
|---|---|---|---|---|---|---|
| **mupdf** (default, content order) | **9.6 % / 0.982** | **0.4 % / 0.991** | **1.8 % / 0.975** | 14.2 % / **0.956** | 1.1 % / 0.960 | 0.0 % / 1.000 |
| mupdf + dehyphenate | 9.7 % / 0.971 | 0.7 % / 0.973 | 1.8 % / 0.975 | 14.2 % / 0.956 | **0.0 % / 1.000** | 0.0 % / 1.000 |
| mupdf + segment | 9.6 % / 0.982 | 0.4 % / 0.991 | 26.3 % / 0.973 | 49.6 % / 0.925 | 1.1 % / 0.960 | 0.0 % / 1.000 |
| mupdf + sort (y,x) | 74.1 % / 0.948 | 2.6 % / 0.986 | 72.8 % / 0.956 | 17.2 % / 0.931 | 92.6 % / 0.653 | 0.0 % / 1.000 |
| **pdfium** (default, content order) | 10.1 % / 0.957 | 0.9 % / 0.969 | 2.1 % / 0.963 | 14.2 % / 0.927 | 1.1 % / 0.960 | 0.0 % / 1.000 |
| mupdf lines → **our ReadingOrderResolver** (Kotlin, JVM) | 73.7 % / 0.948 | 0.4 % / 0.991 | 72.9 % / 0.958 | 15.7 % / 0.949 | 1.1 % / 0.960 | – |
| pdfium text rects → our ReadingOrderResolver | 76.0 % / 0.950 | 40.4 % / 0.968 | 117.2 % / 0.666 | 15.9 % / 0.925 | 12.8 % / 0.605 | – |

Over the 29 real pages: mupdf 7.68 % mean / 1.13 % median CER, bag-F1 0.974; pdfium 7.95 % / 1.59 %, 0.950.
The 14 % on the Constitution is the same for both engines: it comes from the reference (GPO HTML places footnotes and
clause numbers differently), so read that column comparatively only.

**Reading order on multi-column pages.** Neither engine does layout analysis by default; both return the PDF's content
stream order. For the IA OCR layers that order is mostly right (ABBYY wrote column by column), and some DNB pages
interleave where OCR noise ("j", "|") bridges the 4-pt gutter (both engines: CER 9.6–10.1 %, bag-F1 ≥ 0.957). MuPDF's
`sort` and `segment` options made it worse here. Running our own ReadingOrderResolver over the extracted line boxes was
**much worse** (73–117 %): with invisible OCR text the line boxes overlap vertically and the gutter is narrower than the
resolver's 2 % threshold, so it found one column and sorted rows across both. Consequence for `:ocr`: **for PDFs with a
usable text layer, keep the engine's content order; use the resolver only for our own OCR output.** On the synthetic
born-digital two-column page both engines' default order was correct (1.1 %).

**Hyphenation.** MuPDF keeps line-end hyphens as "-\n" (131 / 49 / 88 / 76 left per set) unless `dehyphenate` is set,
which removed them (0 left) except on EB1911, where the hyphen is followed by a column break. PDFium joins its lines
with spaces, leaves some visible hyphens (65 / 26 / 70 / 0 / 61 per set) and **marks other line-end hyphens with
U+FFFE** (188 occurrences: Constitution 77, DNB 70, PSM 23, EB1911 18; e.g. `Presi\uFFFEdent`), a Unicode
non-character that our pipeline did not know. Added `PdfiumText.clean()` (U+FFFE → U+00AD) in `PdfiumTextProbe` plus a
unit test; whether PdfiumAndroid returns the same marker is UNVERIFIED on a device. Chrome's PDFs carry U+00AD
at every soft-hyphen opportunity: MuPDF returned 1011 of them on the 3 synthetic pages, PDFium 13. Normalisers must
strip U+00AD (ours do).

**Ligatures.** Real PDFs from this corpus had no ligature codepoints in their text layers. On the synthetic page whose
text *is* U+FB01/U+FB02, PDFium returned expanded "fi"/"fl"; MuPDF expands too when `preserve-ligatures` is not set
(the C/Java default; PyMuPDF's default flags set it, giving 11 ligature codepoints). Our lenient metric folds NFKC, so CER is
0 for all; **SpeakableTextNormalizer must apply NFKC to ligatures** if MuPDF is ever called with `preserve-ligatures`
(it currently does NFC only).

**Superscripts.** PDFium glued clause numbers to words ("4This") on the Constitution; MuPDF kept them as separate
lines. Minor, but it shows up in TTS.

**Timing (median ms/page, desktop).** Plain text: mupdf 1.1–3.5, pdfium 0.8–7.5. Word boxes: mupdf 1.4–4.0 (native),
pdfium 4.6–15.3 (per-char boxes grouped in Python; on Android each `textPageGetCharBox` is a JNI call, so expect worse,
UNVERIFIED). Word counts agreed within 2.3 % (e.g. 8943 vs 8925 on EB1911, 5856 vs 5725 on the Constitution).

## 4. Rendering benchmark (desktop proxy)

`tools/bench_render.py`; rows `results/render_metrics.csv`; side-by-side crops `results/samples/*_pair.png`. 11 pages
(6 scanned, 5 born-digital) at 150 and 300 dpi, median of 3 runs, RGB. Correctness = pixel agreement with poppler's
`pdftoppm` (an independent third renderer, used only on the box): mean absolute grey difference (0–255) and % pixels
off by > 64.

| Pages | dpi | MuPDF ms | PDFium ms | MuPDF vs poppler | PDFium vs poppler | MuPDF vs PDFium |
|---|---|---|---|---|---|---|
| scanned (6) | 150 | **42.8** | 109.0 | 8.95 / 3.77 % | 7.01 / 2.47 % | 3.96 / 0.58 % |
| scanned (6) | 300 | **158.4** | 257.5 | 6.32 / 3.69 % | 5.81 / 3.23 % | 1.62 / 0.41 % |
| born-digital (5) | 150 | 4.3 | 4.4 | 6.13 / 3.30 % | 9.09 / 5.09 % | 5.30 / 2.41 % |
| born-digital (5) | 300 | **9.2** | 18.8 | 5.37 / 3.27 % | 6.22 / 3.68 % | 3.59 / 1.90 % |

Reference: poppler `pdftoppm` 25.03.0. Sizes matched poppler's except PDFium on 3 Constitution pages (1 px taller,
1651 vs 1650 rows at 150 dpi: rounding); diffs are computed on the common area, so PDFium's born-digital diff may be slightly inflated by that half-pixel scale difference. No blank, missing-glyph or misplaced
renders were seen in the crops checked. Visual check of the
300-dpi crops (Constitution p. 8, synthetic 2-col, DNB p. 101): identical text placement; differences are anti-aliasing
and image-resampling filters. Both are visually correct; MuPDF is 1.6–2.5× faster on scanned pages and 2× on text pages
at 300 dpi. On a phone the Bitmap allocation and JNI copy add a cost not measured here (UNVERIFIED).

## 5. Format coverage

PDFium: PDF only (pypdfium2 refused EPUB/FB2/CBZ test files). MuPDF: PyMuPDF opened and extracted text from a minimal
EPUB 3 and an FB2 we generated, and opened a CBZ (1 page, image only). The fitz AAR's `libmupdf_java.so` contains the
MIME types for EPUB, FictionBook, Mobipocket, XPS, CBZ, SVG, HTML, DOCX (wordprocessingml) and ODT (strings check);
XPS and MOBI were **not** opened on the box (UNVERIFIED). CBR (RAR) is not in the strings list. For the all-format goal
MuPDF would replace separate FB2/MOBI/XPS converters, but **only in `free`** (see §1), so `play` needs those converters
anyway; Readium remains the EPUB reader.

## 6. AGPL / GPL notes (MuPDF)

* GPLv3 section 13 lets a GPL-3.0 work be combined with an AGPL-3.0 work; the combination may be conveyed, the GPL part
  stays GPL, and **the AGPL network-interaction clause (AGPL §13) applies to the MuPDF part**: anyone who modifies MuPDF
  and lets users interact with it remotely over a network must offer them its Corresponding Source.
* On-device use has no network interaction with MuPDF, so §13 is not triggered by the app itself.
* **PC / GPU voice-render server:** keep MuPDF (and PyMuPDF) **out of it**. If the server ever extracts text from user PDFs
  with a modified MuPDF and users interact with it over the network, it must offer source to those users. Unmodified use
  only needs the normal AGPL source offer when conveyed. Simplest rule: the server receives plain text, never PDFs.
* MuPDF cannot be combined with ML Kit (proprietary) in `play`, and our section 7 permission cannot fix that (it only
  covers code whose copyright we hold). See LICENSES.md §E.

## 7. What was not measured

S22 timing, memory and thermal behaviour; JNI cost of per-char boxes; (PdfiumAndroid 2.0.3 vs 3.0.4 API differences: compared, see `PDFIUM_VERSION_DECISION.md`);
MuPDF fitz AAR on a device; XPS/MOBI opening; F-Droid's view of either binary; Readium's PDFium adapter.

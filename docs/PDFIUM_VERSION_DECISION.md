# Decision: PdfiumAndroid 2.0.3 (stable), not 3.0.4-alpha01

Date: 2026-11-27 (America/New_York). Requested by Jojo (lead dev); done by Lens. Status: **decided, implemented, verified
on the box by a real Gradle/AGP build and the JVM tests** (not on a device).

## Decision
`:ocr`'s **`play` flavor** depends on **`io.legere:pdfiumandroid:2.0.3`** (`playImplementation`; stable, released 2026-07-26 12:17 UTC).
The `free` flavor does not. No shim was needed: our code (`PdfiumTextProbe`, `PdfiumText`, now in `src/play`) compiles
**unchanged** against both 2.0.3 and 3.0.4-alpha01. MuPDF is not used; embedded text keeps content-stream order (see `PDF_ENGINE_COMPARISON.md`).

## What was compared (javap of the public API, both artifact sets, 2026-11-27)
Artifacts: `pdfiumandroid`, `pdfiumandroid-api`, `pdfiumandroid-core` (2.0.3 and 3.0.4-alpha01), plus `geokt-android` 1.0.3 for the alpha.

| Our use | 2.0.3 | 3.0.4-alpha01 |
|---|---|---|
| `PdfiumCore()`; `newDocument(ParcelFileDescriptor)` | same | same |
| `PdfDocument.getPageCount()`, `openPage(int)`, `close()` | same | same |
| `PdfPage.getPageWidthPoint()` / `getPageHeightPoint()` (Int), `openTextPage()`, `close()` | same | same |
| `PdfTextPage.textPageCountChars()`, `textPageGetText(int,int)`, `close()` | same | same |
| Page rendering | **we do not render with PDFium**: `PdfRenderer` renders for OCR (DESIGN 2.2). For reference `PdfPage.renderPageBitmap(Bitmap, startX, startY, w, h, ...)` (int form) is identical in both; the `Matrix`/`RectF` overloads differ (below) | |
| Geometry types in the API (rects, points, matrices: `getPageMediaBox`, `textPageGetCharBox`, `textPageGetRect`, `mapPageCoordsToDevice`, `renderPage*` matrix/rect overloads) | `android.graphics.Rect/RectF/Point/PointF/Matrix` | `io.legere.geokt.*` types (`KtImmutableRectF`, `MatrixValues`, ...): the alpha's main change ("Moving away from Rect, RectF, Point, PointF, and Matrix", upstream commits 2026-02-18 ff.), adds a `geokt-android` dependency |
| Extra in the alpha only | | `textPageGetRects(int,int)` (bulk rects), `mapRectToDevice/ToPage`, `renderPageBitmap(Bitmap, MatrixValues, ...)`, a fixed matrix serialization order |
| Native code | `libpdfium.so` / `libpdfiumandroid.so` | **byte-identical** (arm64 `libpdfium.so` SHA-256 `ebbc6aaa2c37c3d54041bf2e14c2bb21946d212ed38bf2c860bb09fcf79d91b9`, `libpdfiumandroid.so` `40a596c8…9589`; same sizes on all four ABIs, same ELF alignment: arm64/x86_64 0x4000, 32-bit 0x1000) |
| Dependencies | api, core (runtime), kotlin-stdlib 2.4.10, Guava 33.6.0-android (runtime) | + `io.legere:geokt` |
| Upstream state | `main` branch release line | `3.x` diverged: 83 commits ahead of 2.0.3, 24 behind; marked pre-release |

The PDF engine behaviour we measured on the desktop (U+FFFE hyphen marker, content-stream order, no word API) is the C
library's, which is **identical bit for bit** in both versions. The only differences are in the Kotlin/Java wrapper.

## Why 2.0.3
1. **Stable vs alpha**, with no functional loss for our use: we call only text-probe methods, identical in both.
2. Same native binaries, so no accuracy, speed or 16 KB difference, and no reason to take an alpha wrapper.
3. 2.0.3 needs fewer dependencies (no geokt) and keeps `android.graphics` types, which Kotlin code in this app already uses.
4. Switching later is cheap: the probe is 60 lines; if we need `textPageGetRects` or geokt types, move to the 3.x line once it is stable.

## Verification (2026-11-27)
* `scripts/run-jvm-tests.sh both` with `PDFIUM_DIR=pdfium203` (default now): **free 99/99, play 100/100** after the play-only split (2026-11-27, America/New_York); the alpha jars compiled and passed the same source earlier the same day (`PDFIUM_DIR=pdfium`).
* Real Gradle/AGP 9.5.3: `:ocr:compileFreeDebugKotlin`, `:ocr:compilePlayDebugKotlin`, androidTest compile of both flavors, `:ocr:testFreeDebugUnitTest` (99/99) and `:ocr:testPlayDebugUnitTest` (100/100). `play` resolves `io.legere:pdfiumandroid:2.0.3` from Maven Central; `free` does not (graph + resolved-file check, including a play `libpdfium.so` positive control).
* Artifact integrity: SHA-256 of the 2.0.3 AARs equals the `.sha256` file on Maven Central (read 2026-11-27):

| AAR | SHA-256 |
|---|---|
| `pdfiumandroid-2.0.3.aar` | `1f07a9160c9a5975d6efff72404c5e49217d46f2651bfe02c67c8afb133e02d7` |
| `pdfiumandroid-api-2.0.3.aar` | `a47a0cc8210d3d435996ccb47a3c666361f8c7cb774efbe58ab02ac478731f3f` |
| `pdfiumandroid-core-2.0.3.aar` | `f80b8d2166f226e0ed0a50b7014cea91e297952c5e0ac158f10ff62c74d7e318` |

  (Not enforced in the build. Use Gradle dependency verification, `gradle/verification-metadata.xml`, when the app repo has a root build.)

## Release risks (for Gauge) — remain even with the stable version
* **On-device behaviour is UNVERIFIED**: `PdfiumTextProbe` has never run on a phone (JNI load, `textPageGetText`, whether U+FFFE appears).
* Community binding (one maintainer, 105 stars, 7 open issues, last push 2026-11-10). Issue #55 (`strtof_l` UnsatisfiedLinkError, API < 26) does not affect minSdk 26; #54 (provenance of bundled third-party licences in the binary) is open, and `LICENSES.md` records the resulting attribution gap.
* 32-bit ABIs (`armeabi-v7a`, `x86`) are 4 KB aligned in both versions; Play's 16 KB rule concerns 64-bit libraries only. An upstream commit (2026-11-10, "force the 32-bit builds to 16K aligned") is unreleased.
* The Kotlin wrapper in 2.0.3 is a different line from the alpha; if upstream abandons 2.x we move to 3.x (then geokt types and a re-check of `PdfiumTextProbe`).
* **If the alpha were ever chosen instead:** pin it by SHA-256 (3.0.4-alpha01: `pdfiumandroid` AAR 407,147 B, `-core` 9,788,401 B, `-api` 45,348 B, `geokt-android-1.0.3` 101,645 B; hashes in `/workspace/pdf-bench/IGNORED_FILES.sha256`) and list it as a release blocker.

## F-Droid (2026-11-27 follow-up)

The `free` flavor does **not** depend on this Maven artifact (implemented the same day; Jojo agreed with `LICENSES.md` §F.4).
`PdfiumTextProbe` / `PdfiumText` live in `src/play`. In `free`, `PdfTextProbeFactory` uses platform `PdfRenderer` /
`PdfRendererPreV` text APIs where available, otherwise `NoEmbeddedTextProbe` (empty text → OCR).
`scripts/check-free-classpath.sh` bans `io.legere` and any pdfium artifact or `.so` in `free`, with a positive control
that `play` contains them. F-Droid practice is to build PDFium from source; a prebuilt `libpdfium.so` has been a review
blocker (fdroiddata issue 3926 / Saber). The 2.0.3 pin above still applies to the `play` flavor.

# `:ocr` module (Lens)

OCR and document-text pipeline for the ebook reader with cloned-voice read-aloud. Start with `DESIGN.md`. Date of checks: 2026-11-27.

**Licence:** GPL-3.0-or-later (working assumption), two flavors: `play` (Google Play, ML Kit under a GPLv3 section 7 permission, finalized 2026-11-29) and `free` (F-Droid, no Google SDKs). See `LICENSE` (verbatim GPL-3.0), `NOTICE`, `LICENSES.md` and `docs/GPL_EXCEPTION.md`.

## Shipped defaults
* **Engine policy:** `play`: `OcrEnginePolicy.SHIPPED`/`PLAY` = `EVIDENCE_ORDER` (Tesseract, ML Kit, PP-OCR). `free`: `OcrEnginePolicy.FREE` (Tesseract, PP-OCR; no ML Kit fast path; Tesseract is the full path). See `DESIGN.md` §3.1, `OcrPageRouter`, `FlavorEngineGuard`.
* **PDF engine:** PdfiumAndroid 2.0.3 in `play` only (Maven Central, `playImplementation`). **`free` does not ship PDFium** (F-Droid practice; `LICENSES.md` §F.4: platform text APIs + OCR on older devices). MuPDF not adopted (`docs/PDF_ENGINE_COMPARISON.md`, `docs/PDFIUM_VERSION_DECISION.md`).
* **Routing:** multi-column pages (column detector) always go to Tesseract. Single-column pages may use ML Kit as a fast path and fall back to Tesseract when confidence is low, the page needs review, ML Kit fails, or the resolver later reports two or more columns.
* **Reference device** for timing, memory and threshold calibration: **Samsung Galaxy S22** (8 GB RAM typical SKU; Snapdragon 8 Gen 1 or Exynos 2200 by region). No on-device OCR numbers exist yet; do not quote the Xeon benchmark seconds as phone estimates. `OcrRequest.maxThreads` stays unset (engine default); prefer the single-thread Tesseract4Android artifact until an S22 thermal test exists.
* **Corpus:** public-domain scans only (Wikisource/Commons, Internet Archive, Gutenberg). The owner will not supply phone-scanned pages; photo-like categories use real PD scans where they can be found, otherwise clearly labeled synthetic degradations of PD scans (`corpus-tools/degrade_scan.py`).

## Files
| Path | What |
|---|---|
| `DESIGN.md` | data model, text map and locator mapping, pipeline (import, text-layer detection, preprocessing, layout, cache/WorkManager, EPUB and PDF export), engines, evidence, limits |
| `CORPUS.md` | corpus plan, categories, storage, metrics, provisional thresholds, harness outline |
| `LICENSE`, `NOTICE` | verbatim GPL-3.0 (fetched from gnu.org, SHA-256 in `NOTICE`) and a short project notice pointing at `docs/GPL_EXCEPTION.md` |
| `LICENSES.md` | licence ledger per flavor, GPL/AGPL re-evaluation, F-Droid rules |
| `docs/PDF_ENGINE_COMPARISON.md` | MuPDF vs PdfiumAndroid study + desktop proxy benchmark (`/workspace/pdf-bench`) |
| `docs/GPL_EXCEPTION.md` | GPLv3 §7 permission for ML Kit (finalized 2026-11-29; LICENSE text + in-app text + caveats). Attribution review still open |
| `build.gradle.kts`, `gradle/libs.versions.toml`, `settings-snippet.gradle.kts`, `consumer-rules.pro`, `src/main/AndroidManifest.xml` | build (verified with Gradle 9.9.2 + AGP 9.5.3 in a throw-away root; see below) |
| `native/tesseract4android/`, `third_party/Tesseract4Android` (vendored, pruned, tag 4.9.0) | Tesseract4Android **built from source** (NDK/CMake) for both flavors; re-created by `scripts/vendor-tesseract4android.sh` |
| `CONTRIBUTING.md`, `scripts/check-dco.sh` | DCO (no CLA), licence rules for contributions |
| `docs/PDFIUM_VERSION_DECISION.md` | why PdfiumAndroid 2.0.3 and not 3.0.4-alpha01 |
| `src/main/kotlin/app/ebook/ocr/` | `OcrGeometry.kt`, `OcrEngine.kt` (contract, aligned with `/workspace/ocr-bench/OcrEngine.kt`), `OcrEngineRegistry.kt` (+ `OcrEnginePolicy.SHIPPED`), `OcrPageRouter.kt` (shipped routing + `ReferenceDevice`), `OcrDocumentModel.kt`; `text/` (`DeHyphenator`, `OcrTextMap`); `layout/` (`ColumnPreSplitter`, `PreSplitMerge`, `PreSplitRecognizer`, `ReadingOrderResolver`, `ParagraphBuilder`, `RoleClassifier`, `ParagraphJoiner`, `PageAssembler`); `pdf/TextLayerAssessor.kt`; `cache/OcrCacheKey.kt`; `eval/OcrMetrics.kt`; `image/BitmapPrep.kt`; `tesseract/` (`TesseractOcrEngine` implemented, `TessNative` seam + real T4A backend, `TessResultMapper`, `TessData` installer); `pdf/PdfiumTextProbe.kt` (+ `PdfiumText` U+FFFE fix); `paddle/PaddleOcrEngine.kt` (stub) |
| `src/main/assets/tessdata/eng.traineddata` | bundled tessdata_fast English (4.1 MB, SHA-256 checked on install) |
| `src/play/kotlin/app/ebook/ocr/` | `mlkit/` (`MlKitOcrEngine`, `MlKitTextMapper`, `MlKitScript`), `flavor/FlavorOcr.kt` (Tesseract + ML Kit) |
| `src/free/kotlin/app/ebook/ocr/flavor/FlavorOcr.kt` | Tesseract-only wiring through `FlavorEngineGuard` |
| `src/test/`, `src/testFree/`, `src/testPlay/` | JVM tests: **97 in the `free` pass, 98 in the `play` pass** (was 75; +14 Tesseract engine, +5 flavor policy, +1 PDFium hyphen marker, +4 free-only, +3 play-only; 2 ML Kit script tests moved to `testPlay`) |
| `scripts/run-jvm-tests.sh`, `scripts/check-free-classpath.sh`, `scripts/gradle-verify.sh` | two-flavor JVM test runner (kotlinc, no Gradle); free-flavor Google-SDK check (source, jar and Gradle-graph modes); real Gradle/AGP verification in a throw-away root |
| `src/androidTest/`, `src/androidTestPlay/` | instrumented harness skeletons (ML Kit ones are play-only) + `assets/corpus-mini/thresholds.json` (provisional); **compile in both flavors through Gradle (2026-11-27); never run on a device** |
| `corpus-tools/seed_from_bench.py` | seeds corpus v0 from the benchmark (read-only on it) |
| `corpus-tools/degrade_scan.py` | labeled synthetic degradations (skew, low-light, blur, curve) of a PD scan |

## Tesseract4Android source build and Gradle build
* After cloning, the Tesseract/Leptonica/libjpeg/libpng sources are already in `third_party/Tesseract4Android` (vendored from https://github.com/adaptech-cz/Tesseract4Android.git tag 4.9.0, commit `15c534717b1cb58261b58d4e4c1200c7f81f668c`, with the documented removals in that directory's `VENDOR.txt` excluded; re-create with `scripts/vendor-tesseract4android.sh` and check with `scripts/check-vendor-tesseract4android.sh`). Merge `settings-snippet.gradle.kts` into the app's settings (`:ocr` and `:tesseract4android`).
* Toolchain pins (verified on the box 2026-11-27): Gradle 9.9.2, AGP 9.5.3, Android platform 35, **NDK r27d (27.3.13750724)**, **CMake 3.31.6**. Overrides: `-Pocr.ndk.version`, `-Pocr.cmake.version`, `-Pocr.abis=arm64-v8a`.
* `scripts/gradle-verify.sh [all|native|compile|test|free-check]` generates a throw-away root in `/tmp/gverify` and runs it (default ABI arm64-v8a; `OCR_ABIS=all` for all four).
* **Result 2026-11-27 (box, Gradle 9.9.2, AGP 9.5.3):** `:tesseract4android:assembleRelease` built for all four ABIs (all-ABI AAR SHA-256 `fde2ca14…01ac`, not reproducibility-checked; 16 KB alignment of arm64-v8a and x86_64 libraries measured with readelf); its public Java API equals the previously vendored AAR's. `:ocr` compiled for `free` and `play` including androidTest sources; Gradle unit tests: **free 97/97, play 98/98**; the free dependency-graph check passed with its play control.
* **Not verified:** inside the real app project; F-Droid's build server (NDK/CMake availability, `fdroid scanner`); R8/minify (keep rules added to `consumer-rules.pro`); any run on a device or emulator (an emulator exists on the box but belongs to another agent and was not used); the natively built libraries' OCR output (no bit-for-bit or accuracy comparison with the old AAR; sizes differ slightly: libtesseract arm64 4.30 MB vs 4.16 MB, different NDK).

## What was and was not verified (JVM / kotlinc)
* **Compiled** with kotlinc 2.4.21 (JVM target 17) against real jars and Robolectric's `android-all`: `src/main` + `src/free` with all Google and Pdfium jars filtered out of the class path, and `src/main` + `src/play` with ML Kit 16.0.1 / play-services, Tesseract4Android 4.9.0 `classes.jar` and PdfiumAndroid **2.0.3** jars (`PDFIUM_DIR=pdfium` selects the 3.0.4-alpha01 jars instead).
* **Run:** `scripts/run-jvm-tests.sh both` on 2026-11-27: `free` 97/97 and `play` 98/98 passing (JUnit console 6.1.3), plus the free jar scan (ok); the same counts pass under Gradle. The original 75 tests are included, including the shipped-router suite, speakable-text normalizer, language policy, PDF text-API gate, raw-cache debug flag, footnote toggle, parity of CER/WER/bag-F1 with the benchmark's `metrics.csv` for all 12 Tesseract-fast pages, and exact reproduction of the benchmark's column pre-split crops on p04/p05.
* **Compiled through Gradle but never run:** `src/androidTest`, `src/androidTestPlay`.
* **Not verified anywhere:** ML Kit on a device (accuracy, speed, confidence semantics, coordinate space, cancellation, 16 KB behaviour of our usage); `PreSplitRecognizer` and `BitmapPrep` on real bitmaps; the real Tesseract4Android backend and `PdfiumTextProbe` on a device (JVM tests use a fake native layer; stop() semantics and `maxInstances` > 1 need the S22); `PdfRenderer` text probe (interface only); WorkManager code (design only); EPUB and PDF export (design only); PP-OCR engine (stub); dewarp; Readium `Locator` field names; every heuristic threshold (they are starting values; tests use synthetic pages except the pre-split and metrics parity).
* Bench inputs were read only. `/workspace/ocr-bench/results/RESULTS.md` and `metrics.csv` were accidentally regenerated once at 06:48 EST on 2026-11-27 (inputs unchanged, numbers matched); both bench folders are now git repos with a baseline commit.

## Run the JVM tests without Gradle (as done on the box)
`scripts/run-jvm-tests.sh both` (or `free` / `play`); output in `/tmp/lens-ocr-out/{free,play}`.

Optional bench tree: `benchParity` and the p04–p06 pre-split pin tests read `ocr-bench` only when you set `OCR_BENCH_DIR` (or, under Gradle, `-Pocr.benchDir=/path/to/ocr-bench`, which becomes `-Docr.bench.dir`). Example: `OCR_BENCH_DIR=/workspace/ocr-bench scripts/run-jvm-tests.sh both`. When the variable/property is unset or the directory is missing, those tests are skipped with a JUnit Assumption — they do not fail, and CI / F-Droid builds must not hard-code `/workspace/ocr-bench`.

Manual equivalent:
`kotlinc -jvm-target 17 -Xplugin=<kotlinx-serialization-compiler-plugin.jar> -cp <jars> -d out-main $(find src/main -name '*.kt')`, same for `src/test` with `out-main` + JUnit on the class path, then
`java -jar junit-platform-console-standalone-6.1.3.jar execute --class-path ... --scan-class-path out-test`. Jar list used: kotlin-stdlib 2.4.21, coroutines-core-jvm 1.11.0, serialization-core/json-jvm 1.13.0, ML Kit text-recognition 16.0.1 + its AAR dependencies, lifecycle-common-jvm 2.11.1, android-all.

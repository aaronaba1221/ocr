# Emulator androidTest results (Lens, 2026-11-27, America/New_York)

**FUNCTIONAL EVIDENCE ONLY.** One x86_64 emulator, **no KVM** (`-accel off`, software GPU), so a full-size page took 3-7 minutes.
No timing claim and **no Samsung Galaxy S22 claim** can be made from anything below. Everything the S22 still has to answer is in section 6.

Emulator: AVD `ocr-test`, API 35 (`android-35-ext15`, Google APIs, x86_64), `ro.build.version.sdk_extensions` = **15** (read with
`getprop` on the emulator, not the S22). Tesseract4Android 4.9.0 built from source for x86_64 (Tesseract 5.5.1), eng traineddata
bundled. Assets: `scripts/prepare-device-assets.sh`; runner: `scripts/run-device-tests.sh`.

## 1. What actually ran, per flavor

Only the **free** flavor was ever run on the emulator. **The play flavor never ran**: no ML Kit test, no PdfiumAndroid test
(including the U+FFFE check) executed. Those results do not exist yet.

| Test (free flavor) | Result | Evidence |
|---|---|---|
| PdfDocumentSpikeInstrumentedTest.reportWhatPdfDocumentEmitsForTransparentText | PASS | logcat of run 2 (no report XML kept) |
| PdfRendererTextInstrumentedTest.imageOnlyPdfHasNoTextLayerInEveryProbe | PASS | run 2 logcat |
| PdfRendererTextInstrumentedTest.pdfRendererPreVProbeWorksWithSExtension13 | PASS | run 2 logcat (S-ext 15 >= 13) |
| PdfRendererTextInstrumentedTest.factoryPicksPdfRendererOnApi35AndItsTextMatchesDesktop | PASS | run 2 logcat |
| PdfRendererTextInstrumentedTest.corruptFileFailsWithIoExceptionNotACrash | PASS | run 2 logcat |
| TesseractEngineInstrumentedTest.singleColumnBenchPagesMatchDesktopCerInBenchLanguages | PASS for **p07 only** (p01, p08 logged in killed runs) | run 4 XML |
| TesseractEngineInstrumentedTest.maxInstancesOneSerializesConcurrentCalls | PASS | run 4 XML: peak 1 parallel native recognition, 1 session |
| TesseractEngineInstrumentedTest.bundledEnglishModelChecksumMatchesInstalledFile | PASS | run 4 XML |
| TesseractEngineInstrumentedTest.cancelMidRecognition... (stop()) | **FAIL**, two different ways | section 3 (bugs 1 and 2) |
| TesseractEngineInstrumentedTest.maxInstancesTwoRunsTwoInParallelAndReusesWorkers | run 4: overlap observed (peak 2, 2 sessions), then **test bug** (sampler thread threw InterruptedException, process crashed; fixed in the test). Run 5: **process crashed** at about 28 s | section 3 (bug 2) |
| TesseractEngineInstrumentedTest: nativeLibraryLoads..., hocrIsOnlyReturned..., repeatedCancelsDoNotLeak..., cancelBeforeNativeStart..., closeWhileRecognizing..., foreign pages, two-column pages, CER p02 p03 p09-p12 | **NEVER RAN** | killed for time / crashed run |

In run 1 (before the OcrMetrics fix, bug 3 below) the two PdfRenderer text tests failed with ExceptionInInitializerError; everything else in run 1 was not reached.

## 2. Tesseract CER on the emulator vs the desktop (lenient, same normalisation)

| page | emulator Tesseract4Android 5.5.1 (eng) | desktop tess_fast (5.5.0) |
|---|---|---|
| p01 | 0.0045 | 0.0020 |
| p07 | 0.0088 | 0.0088 |
| p08 | 0.0168 | 0.0155 |

Three of the nine single-column pages. p09-p11 were not run with their bench languages, so no mean over the nine exists.
Within +1 point of the desktop on all three, p07 identical. **ML Kit was not measured** (play flavor never ran): there is no ML Kit CER.

## 3. Bugs found

1. **`TessBaseAPI.stop()` does nothing for our recognition path.** `recognizeWords()` started recognition with `getUTF8Text()`.
   In Tesseract4Android 4.9.0 only `nativeGetHOCRText` installs the cancel monitor (`tessbaseapi.cpp` lines ~617-622);
   `nativeGetUTF8Text` calls `GetUTF8Text()` without a monitor, and the Javadoc says stop() cancels "recognition started by
   getHOCRText(int)". Measured (run 4): coroutine cancel returned in 81 ms, but the native recognition ended **149 s after
   stop()**, in a run that takes 175 s in total. Patch (committed separately, **UNVERIFIED on a device**): start recognition
   with `api.getHOCRText(0)` and read results through the ResultIterator. Run 5 used it together with the
   ac6e1dd teardown changes and still did not abort within 12 s (bug 2); recognition has no cancel check during layout
   analysis, only per word, so latency before the first word is not covered.
2. **Open risk in HEAD's `destroy()` (ac6e1dd), not in my files.** It waits 10 s for the worker, then `shutdownNow()` and calls
   `session.recycle()` from the caller thread while the native thread may still be inside Tesseract. With stop() ineffective,
   that is a use-after-free. In run 5 the stop test failed with "cancelAndJoin ... joined in 15876 ms" (10 s + 2 s waits, so the
   native run had not ended), and the **next test crashed the whole process** about 30 s later. Cause of the crash is **not
   proven** (no tombstone captured); this is the likely one. Suggested fix: never recycle from another thread; leave a queued
   recycle on the worker's own executor (which runs after the native call returns) and do not block the cancelling caller.
3. **`OcrMetrics` used `(?U)` in a regex**, which is a PatternSyntaxException on Android's ICU regex engine (class init failed, so
   the whole metrics object was unusable on a device). Fixed: Unicode White_Space spelled out as a character class; JVM test added.
4. Test-only: sampler thread in my concurrency test crashed the process (InterruptedException); fixed.

## 4. PdfRenderer text (API 35, emulator)

On a 3-page excerpt of the GPO Constitution (public domain, 14/1/11 line-end hyphens): PdfRenderer and PdfRendererPreV both
returned text identical to desktop PDFium after normalisation (bag-of-words F1 1.0000, lenient CER 0.0000), with **no U+FFFE and no
U+00AD**: line-end hyphens arrive as a plain `-` followed by a newline (14, 1, 11 occurrences). So the free flavor's platform probe
needs the de-hyphenation step, not `PdfiumText.clean`. Image-only PDF: 0 characters (verdict NONE). Corrupt file: IOException.
Whether PdfiumAndroid itself returns U+FFFE on Android is **still unverified** (play flavor never ran).

## 5. How to reproduce

```
scripts/prepare-device-assets.sh
OCR_ABIS=x86_64 ANDROID_SERIAL=<your serial> scripts/run-device-tests.sh free ocr.pages=p07,p08
OCR_ABIS=x86_64 ANDROID_SERIAL=<your serial> scripts/run-device-tests.sh play class=app.ebook.ocr.PdfiumTextInstrumentedTest
```
Functional tests use a 1400 px long side (`maxLongSidePx`); accuracy tests use the full page.

## 6. Still needs the real Samsung Galaxy S22

Every timing and memory number; maxInstances > 1 limits and thermals; stop() latency with the patch and with HEAD's teardown
(and the process crash above); ML Kit CER on p01-p03 and p07-p12 and its fast-path timing; PdfiumAndroid U+FFFE behaviour and
Pdfium vs PdfRenderer on the S22's own PDF stack; arm64 native code paths (the emulator ran x86_64).

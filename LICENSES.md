# `:ocr` dependency and licence ledger

Checked 2026-11-27 (America/New_York). "POM" = `<licenses>` read from the artifact's POM in the named repository that day. Not legal advice.
Legend: OK permissive and verified | WATCH verified, needs action or attribution | FLAG copyleft/proprietary trap | UNVERIFIED not confirmed.
Deeper rationale and the engine benchmark audit: `/workspace/ocr-bench/licenses/LICENSE_AUDIT.md` (primary sources, raw copies in `licenses/src`).
PDF engine study: `docs/PDF_ENGINE_COMPARISON.md`. Exception text: `docs/GPL_EXCEPTION_DRAFT.md`.

## 0. Project licence and flavors (working assumption, not final)

* **The app is GPL-3.0-or-later** (user: "License should be gpl-compatible open source"; the exact GPL version is a
  working assumption). GPL-3.0 accepts Apache-2.0 code; **GPL-2.0-only would not** (Apache-2.0's patent and
  indemnity terms are incompatible with GPLv2), which is one reason to stay on v3.
* **Two product flavors** (dimension `distribution`), decided by the user 2026-11-27: ship on Google Play **and** F-Droid.

| | `play` (Google Play) | `free` (F-Droid) |
|---|---|---|
| Our code | GPL-3.0-or-later **+ section 7 additional permission for Google ML Kit** (DRAFT, `docs/GPL_EXCEPTION_DRAFT.md`) | GPL-3.0-or-later (the permission is in LICENSE but unused) |
| OCR engines | ML Kit (fast path, proprietary) + Tesseract | Tesseract only (full path); PP-OCRv5/ONNX optional |
| Google SDKs | ML Kit + its Play services / Firebase / Transport internals | **none** (no `com.google.mlkit`, `com.google.android.gms`, `com.google.firebase`, `com.google.android.play`) |
| Third-party GPL/AGPL code | **not allowed** (cannot be combined with proprietary ML Kit; our permission cannot cover others' code) | allowed if GPL-3-compatible (AGPL via GPLv3 §13; GPL-2.0-or-later) |
| PDF engine | PdfiumAndroid (Apache-2.0) | PdfiumAndroid (recommended); MuPDF possible but not adopted |
| How it is enforced | `playImplementation` / `src/play` | `scripts/check-free-classpath.sh` (jar scan **passes on the box**; Gradle classpath mode **never run, UNVERIFIED**), `FreeFlavorTest` (classpath scan + `Class.forName`), `FlavorEngineGuard` at runtime |

**Before the exception is used:** every copyright holder of our code must agree (past and future contributors), see
`docs/GPL_EXCEPTION_DRAFT.md` section 3 for DCO/CLA wording. Until then the `play` build is not distributable under
our own licence.

## A. In the build (`build.gradle.kts`)
| Dependency | Version | Flavors | Licence | Checked against | Flag |
|---|---|---|---|---|---|
| kotlinx-coroutines-core | 1.11.0 | both | Apache-2.0 | POM https://repo1.maven.org/maven2/org/jetbrains/kotlinx/kotlinx-coroutines-core/1.11.0/ | OK |
| kotlinx-serialization-json | 1.13.0 | both | Apache-2.0 | POM (same repo path) | OK |
| kotlin-stdlib / KGP / serialization plugin | 2.4.21 | both | Apache-2.0 | stdlib POM; plugin POM licence not read | OK (plugin licence UNVERIFIED) |
| Android Gradle Plugin | 9.5.3 | build only | Apache-2.0 | POM https://dl.google.com/dl/android/maven2/com/android/tools/build/gradle/9.5.3/ | OK |
| **Tesseract4Android** (now a real `implementation`; engine implemented) | 4.9.0, **vendored** `vendor/maven/cz/adaptech/tesseract4android/tesseract4android/4.9.0/` (AAR + POM, served by an `exclusiveContent` file repo) | both | Apache-2.0 (GitHub API `spdx_id`; the POM has no licence element). Bundles Tesseract 5.5.1 (Apache-2.0), Leptonica 1.85.0 (BSD-2-style custom text), libjpeg v9f (IJG; text not read), libpng 1.6.48 (libpng licence; text not read) | AAR SHA-256 `bce5d6413a1a5ae3d7240033fbbc851ba3217d0a08d9769400e17a077f42cb2a`, enforced at configuration time and in `vendor/maven/SHA256SUMS`; one-time origin https://jitpack.io/cz/adaptech/tesseract4android/tesseract4android/4.9.0/ | WATCH: attribution for bundled C libraries; IJG/libpng texts UNVERIFIED. **F-Droid:** a binary AAR committed to the repo is not "from source"; see section F |
| **tessdata_fast `eng.traineddata`** (now **bundled** as an asset, copied to app storage on first run with SHA-256 check) | tessdata_fast HEAD 87416418… (2026-11-27), SHA-256 `7d4322bd…70b2`, 4,113,088 B | both | Apache-2.0 (GitHub API, repository-level) | audit section A | OK; per-file provenance not read (UNVERIFIED). Attribution in notices |
| pdfiumandroid (+ `-api`, `-core`, `geokt-android` 1.0.3, Guava 33.6.0-android runtime) | **3.0.4-alpha01** | both | Apache-2.0 (POMs: pdfiumandroid, geokt, Guava); wraps PDFium (BSD-3-Clause upstream, not re-read) which bundles FreeType (FTL or GPL-2.0, dual), libjpeg-turbo, OpenJPEG, lcms2, zlib, etc. (bundled list not read from this AAR, UNVERIFIED; upstream issue #54 asks for this provenance) | Maven Central POMs | WATCH: **alpha**; stable 2.0.3 exists. FreeType must be taken under the FTL (not GPL-2.0-only) for GPLv3 compatibility (UNVERIFIED which notice the binary carries) |
| **ML Kit Text Recognition (bundled)** `com.google.mlkit:text-recognition` (+ `-chinese`, `-devanagari`, `-japanese`, `-korean`, optional) | 16.0.1 | **`play` only** (`playImplementation`) | **ML Kit Terms of Service** (POM). Proprietary; no reverse engineering/extraction of models; SDK may contact Google servers and sends usage metrics (audit section B) | POM + Google Maven metadata | **FLAG: proprietary.** Allowed only under our section 7 additional permission (DRAFT). **F-Droid will not accept it**: F-Droid forbids Google Play Services, Firebase and proprietary SDKs. Disclose in the privacy statement |

## B. Test-only
| Dependency | Version | Licence | Checked against | Flag |
|---|---|---|---|---|
| JUnit Jupiter / Platform / BOM | 6.1.3 | EPL-2.0 (POM) | https://repo1.maven.org/maven2/org/junit/jupiter/junit-jupiter/6.1.3/ | OK for test scope (not shipped) |
| JUnit 4 (pulled by androidx.test.ext:junit) | not checked | EPL-1.0 (from general knowledge) | not read | UNVERIFIED |
| androidx.test: ext-junit 1.3.0, runner 1.7.0, core 1.7.0 | as listed | Apache-2.0 (POM, core not read) | https://dl.google.com/dl/android/maven2/androidx/test/... | OK |
| ocr-bench pages (fixtures) | n/a | scans public domain (Commons metadata); GT text CC BY-SA 4.0 (Wikisource) | audit section D | **WATCH:** attribution + share-alike; keep out of the app |

EPL is GPL-incompatible, but test dependencies are not distributed with the app, so this does not matter.

## C. Catalogued but NOT in the build
| Component | Version | Licence | Checked against | Verdict |
|---|---|---|---|---|
| ONNX Runtime Android | 1.32.0 | MIT (POM) | Maven Central | OK both flavors; AAR 59.3 MB all ABIs; arm64 libs 16 KB aligned (audit). `FlavorEngineGuard` allows it in `free` |
| PP-OCRv5 mobile det/rec weights | cards 2025-07..10 | Apache-2.0 (Hugging Face model cards) | audit | OK both flavors |
| RapidOCR ONNX conversions | 3.10.0 | README says Apache-2.0; MODEL_LICENSES capture was a 404 | audit | **UNVERIFIED**; prefer converting official Paddle models ourselves |
| PaddleOCR code | 3.7.0 | Apache-2.0 | audit | OK |
| OpenCV | 5.1.0 | Apache-2.0 (POM) | Maven Central | OK; only if Leptonica is insufficient |
| **MuPDF** `com.artifex.mupdf:fitz` | 1.28.5 | **AGPL-3.0-or-later** (POM "GNU Affero GPL"; upstream README "version 3 ... or any later version") or Artifex commercial | https://maven.ghostscript.com/com/artifex/mupdf/fitz/1.28.5/ | see section E; not adopted |
| Readium kotlin-toolkit | 3.4.0 | BSD-3-Clause (POM) | Maven Central | OK; reader module's concern |
| WorkManager | 2.12.0 | Apache-2.0 (POM) | Google Maven | OK |
| ML Kit unbundled (Play services) | 19.0.2 / 16.0.2 | ML Kit ToS | Google Maven metadata | `play` only; needs Play services + model download |
| ML Kit Document Scanner | 16.0.0 | ML Kit ToS (separate terms not read) | audit | `play` only; Play services, 1.7 GB RAM minimum, terms UNVERIFIED |

## D. Export-related libraries
| Item | Licence | Verdict under GPL-3.0-or-later |
|---|---|---|
| OpenPDF | MPL-2.0 OR LGPL-2.1+ | Compatible (MPL-2.0 is GPL-compatible by its secondary-licence clause, LGPL-2.1+ too). Android compatibility (java.awt) UNVERIFIED. Not used |
| Apache PDFBox / PdfBox-Android | Apache-2.0 | Compatible; PdfBox-Android stale (2024-03-18). Not used |
| epublib | no licence detected, historically LGPL | **UNVERIFIED, avoid.** EPUB is written with `ZipOutputStream` (no dependency) |
| epub4j | Apache-2.0 | OK alternative, unnecessary |
| Own PDF writer (planned) | our code | do not embed unlicensed fonts |

## E. GPL / AGPL re-evaluation (what changed now that the app is GPL)

The old ledger excluded every copyleft library because the app could be closed source. Now our own licence is
compatible with GPL-3 code, but **the `play` flavor contains proprietary ML Kit**, and our section 7 permission covers
only code whose copyright we hold. Therefore every third-party GPL/AGPL component is **`free` only**.

| Component | Licence (verified how) | Compatible with GPL-3.0-or-later? | `play` | `free` | Notes |
|---|---|---|---|---|---|
| **MuPDF** | AGPL-3.0-or-later (upstream COPYING + README, POM) | Yes, via GPLv3 §13 (AGPL parts keep AGPL §13 network clause) | **No** (ML Kit). Only with an Artifex commercial licence | Possible | Artifex's Android guide: AGPL apps "may not use ... Google Play Services". A `free`-only MuPDF = **two PDF code paths to test** (MuPDF in `free`, PDFium in `play`). Not adopted; see docs/PDF_ENGINE_COMPARISON.md. F-Droid: `maven.ghostscript.com` is not a trusted repo, so a source build would be needed (UNVERIFIED). **Server:** keep MuPDF out of the PC/GPU voice-render server (AGPL §13 would oblige a source offer to network users of a modified copy) |
| **Ghostscript** | AGPL-3.0-or-later (earlier audit) | Yes, via §13 | **No** | Possible | Not needed; no plan to use |
| **iText 7** | AGPL-3.0 / commercial (earlier audit; "or later" not checked) | Yes if AGPL-3.0 | **No** | Possible | Not needed (own PDF writer planned) |
| **DjVuLibre** | top-level COPYING is GPL v2 text; libdjvu headers (e.g. `DjVuDocument.h`) say "GPL Version 2 **or (at your option) any later version**" plus a LizardTech patent-grant note (read 2026-11-27). Every file and the Android ports were not checked: UNVERIFIED | Yes (GPL-2.0-or-later → may be used under GPL-3) if all linked files say "or later" | **No** unless DjVuLibre's authors grant a similar permission (impractical) | Yes | DjVu support = `free` only, or render DjVu via a non-GPL decoder (none evaluated). Re-check every file actually compiled |
| Tesseract, Leptonica, Tesseract4Android, PDFium, PdfiumAndroid, ONNX Runtime, PP-OCR, Kotlin libs | Apache-2.0 / BSD / MIT | Yes (Apache-2.0 is GPL-3 compatible, **not** GPL-2-only compatible) | Yes | Yes | attribution + NOTICE files |
| Modules outside `:ocr` (not checked by Lens) | e.g. Piper `piper1-gpl` (GPL-3.0), espeak-ng (GPL-3.0-or-later), libmobi (LGPL-3.0) — from general knowledge, UNVERIFIED | Yes | **No for GPL ones** (same reason as MuPDF) | Yes | **Owners of the TTS/reader modules must check this.** A GPL phonemiser in the `play` APK alongside ML Kit breaks the plan |

**GPL dependency check for `:ocr` (2026-11-27):** the `:ocr` runtime classpath in both flavors contains **no**
GPL/AGPL/LGPL library: coroutines, serialization, Tesseract4Android (+ bundled C libraries), PdfiumAndroid (+ api,
core, geokt, Guava) and, in `play` only, ML Kit and its Google dependencies. Bundled C code inside PDFium (FreeType's
dual FTL/GPL-2.0 licence) needs confirmation that it is used under the FTL (UNVERIFIED).

## F. F-Droid (the `free` flavor)

Source: https://f-droid.org/docs/Inclusion_Policy/ (read 2026-11-27).
* "Google Play Services and Firebase and Crashlytics and proprietary ad/tracking SDKs are strictly forbidden";
  upstream must offer "a build flavour that does not require these dependencies". → our `free` flavor.
* "All binary dependencies including JAR files must originate either from source compilation or Debian";
  prebuilt FLOSS binaries are allowed only from trusted repos: Maven Central, Google Maven, OSS Sonatype, OSS JFrog,
  **JitPack.io** and Clojars.
  * **Tesseract4Android 4.9.0:** our vendored AAR in `vendor/maven` is a binary committed to the repo; F-Droid's
    scanner will most likely flag it. Options: (a) in the F-Droid recipe, build Tesseract4Android from source
    (srclib); (b) resolve it from JitPack for the `free` flavor (F-Droid trusts JitPack; we excluded JitPack as a
    project repository earlier). Open question.
  * **PdfiumAndroid**: Maven Central, Apache-2.0 → allowed as a prebuilt (the PDFium binary inside must still be
    FLOSS; it is BSD-3 plus bundled FLOSS libraries).
  * **tessdata** (`eng.traineddata`, data, Apache-2.0) is an asset; F-Droid allows freely licensed assets.
  * **MuPDF**: `maven.ghostscript.com` is not trusted → source build needed if ever used.
* ML Kit (even the bundled, model-in-APK variant) is proprietary, so it can never be in `free`.

## G. Notices screen / attribution (to do, not done)
Generate the in-app notices from this ledger per flavor (the `free` list must not mention ML Kit as included). The
plain-language text for the exception is in `docs/GPL_EXCEPTION_DRAFT.md` section 2. The GPL-3.0 text and the
Apache-2.0 NOTICE files of Tesseract/Leptonica/PDFium must be shipped.

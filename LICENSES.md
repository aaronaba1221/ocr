# `:ocr` dependency and licence ledger

Checked 2026-11-27 (America/New_York). "POM" = `<licenses>` read from the artifact's POM in the named repository that day. Not legal advice.
Legend: OK permissive and verified | WATCH verified, needs action or attribution | FLAG copyleft/proprietary trap | UNVERIFIED not confirmed.
Deeper rationale and the engine benchmark audit: `/workspace/ocr-bench/licenses/LICENSE_AUDIT.md` (primary sources, raw copies in `licenses/src`).
PDF engine study: `docs/PDF_ENGINE_COMPARISON.md`; PdfiumAndroid version decision: `docs/PDFIUM_VERSION_DECISION.md`. Project licence files: `LICENSE` (verbatim GPL-3.0, fetched from https://www.gnu.org/licenses/gpl-3.0.txt on 2026-11-29, SHA-256 `3972dc9744f6499f0f9b2dbf76696f2ae7ad8af9b23dde66d6af86c9dfb36986`) and `NOTICE` (GPL-3.0-or-later plus a pointer to the play-flavor §7 permission). Exception text: `docs/GPL_EXCEPTION.md` (finalized 2026-11-29; attribution review still open). Contributor terms: `CONTRIBUTING.md` (DCO).

## 0. Project licence and flavors (working assumption, not final)

* **The app is GPL-3.0-or-later** (user: "License should be gpl-compatible open source"; the exact GPL version is a
  working assumption). GPL-3.0 accepts Apache-2.0 code; **GPL-2.0-only would not** (Apache-2.0's patent and
  indemnity terms are incompatible with GPLv2), which is one reason to stay on v3.
* **Two product flavors** (dimension `distribution`), decided by the user 2026-11-27: ship on Google Play **and** F-Droid.

| | `play` (Google Play) | `free` (F-Droid) |
|---|---|---|
| Our code | GPL-3.0-or-later **+ section 7 additional permission for Google ML Kit** (finalized 2026-11-29, `docs/GPL_EXCEPTION.md`) | GPL-3.0-or-later (the permission is in LICENSE but unused) |
| OCR engines | ML Kit (fast path, proprietary) + Tesseract | Tesseract only (full path); PP-OCRv5/ONNX optional |
| Google SDKs | ML Kit + its Play services / Firebase / Transport internals | **none** (no `com.google.mlkit`, `com.google.android.gms`, `com.google.firebase`, `com.google.android.play`) |
| Third-party GPL/AGPL code | **not allowed** (cannot be combined with proprietary ML Kit; our permission cannot cover others' code) | allowed if GPL-3-compatible (AGPL via GPLv3 §13; GPL-2.0-or-later) |
| PDF engine | PdfiumAndroid 2.0.3 (Apache-2.0, `playImplementation`) | Platform `PdfRenderer` / `PdfRendererPreV` text APIs (API 35+ / 31–34 with S-ext 13); otherwise no text layer (OCR). No Pdfium. MuPDF not used |
| Tesseract4Android | built from source (vendored, pruned tree, same build for both flavors) | same |
| How it is enforced | `playImplementation` / `src/play` | `scripts/check-free-classpath.sh`: source scan, jar scan, Gradle graph and resolved-file scan (bans ML Kit / gms / Firebase **and** `io.legere` / any pdfium artifact or `.so`), with positive controls (play contains ML Kit and Pdfium, including `libpdfium.so`); `FreeFlavorTest` / `FreePdfTextFactoryTest`; `FlavorEngineGuard` at runtime |

**Copyright holders and the exception.** As reported by Jojo (lead dev) on 2026-11-27, **the user is currently the sole
copyright holder** of the app code, so the section 7 exception is theirs to grant (not independently verified).
**Open items (not the exception text):** authorship questions for AI-assisted code, and any third-party files, remain
to be reviewed. The mechanism for future contributors is the **DCO** (`CONTRIBUTING.md`, decided 2026-11-27; **no CLA**).
The exception text was **finalized as is by the copyright holder, risk accepted without counsel review, 2026-11-29**
(`docs/GPL_EXCEPTION.md`) and is to be placed in `LICENSE`. Attribution review remains open.

## A. In the build (`build.gradle.kts`)
| Dependency | Version | Flavors | Licence | Checked against | Flag |
|---|---|---|---|---|---|
| kotlinx-coroutines-core | 1.11.0 | both | Apache-2.0 | POM https://repo1.maven.org/maven2/org/jetbrains/kotlinx/kotlinx-coroutines-core/1.11.0/ | OK |
| kotlinx-serialization-json | 1.13.0 | both | Apache-2.0 | POM (same repo path) | OK |
| kotlin-stdlib / KGP / serialization plugin | 2.4.21 | both | Apache-2.0 | stdlib POM; plugin POM licence not read | OK (plugin licence UNVERIFIED) |
| Android Gradle Plugin | 9.5.3 | build only | Apache-2.0 | POM https://dl.google.com/dl/android/maven2/com/android/tools/build/gradle/9.5.3/ | OK |
| **Tesseract4Android 4.9.0, BUILT FROM SOURCE** by `:tesseract4android` (`native/tesseract4android`) from the vendored, pruned `third_party/Tesseract4Android`, tag 4.9.0 = commit `15c534717b1cb58261b58d4e4c1200c7f81f668c` (upstream https://github.com/adaptech-cz/Tesseract4Android.git; `scripts/vendor-tesseract4android.sh`, `VENDOR.txt`). One build for both flavors; no prebuilt AAR, no JitPack, no prebuilt `.so` | 4.9.0 | both | Wrapper: Apache-2.0 (upstream repo LICENSE, GitHub API `spdx_id`). **In-tree C/C++ sources, licences read from the vendored files 2026-11-27 and still present after the prune:** Tesseract 5.5.1 Apache-2.0 (`tesseract/src/LICENSE`); Leptonica 1.85.0 BSD-2-clause-style (`leptonica/src/leptonica-license.txt`, "Copyright 2001-2020 Leptonica"); libjpeg 9f = **IJG licence** (`libjpeg/src/README`: if only executable code is distributed, the documentation must state that the software is "based in part on the work of the Independent JPEG Group"); libpng 1.6.48 = PNG Reference Library License v2 (`libpng/src/LICENSE`, zlib-style) | Vendored tree contents (fuzzing seed ZIPs excluded); the AAR built from it (arm64: libjpeg 300 KB, libleptonica 3.0 MB, libpngx 230 KB, libtesseract 4.3 MB; 64-bit ABIs 16 KB aligned, measured) | OK. **WATCH:** attribution texts (IJG sentence mandatory in the notices screen; Leptonica, libpng, Tesseract notices). IJG and PNG licences are generally treated as GPL-compatible (FSF list, from memory: UNVERIFIED this session). Build: NDK r27d + CMake 3.31.6, see section F |
| **tessdata_fast `eng.traineddata`** (now **bundled** as an asset, copied to app storage on first run with SHA-256 check) | tessdata_fast HEAD 87416418… (2026-11-27), SHA-256 `7d4322bd…70b2`, 4,113,088 B | both | Apache-2.0 (GitHub API, repository-level) | audit section A | OK; per-file provenance not read (UNVERIFIED). Attribution in notices |
| pdfiumandroid (+ `-api`, `-core`, Guava 33.6.0-android runtime) | **2.0.3 stable** (not the 3.0.4-alpha01; `docs/PDFIUM_VERSION_DECISION.md`) | **`play` only** (`playImplementation`) | Apache-2.0 (POM of pdfiumandroid 2.0.3 read 2026-11-27; Guava POM); wraps PDFium (BSD-3-Clause upstream, not re-read) which bundles FreeType (FTL or GPL-2.0, dual), libjpeg-turbo, OpenJPEG, lcms2, zlib, etc. (bundled list not read from this AAR, UNVERIFIED; upstream issue #54 asks for this provenance) | Maven Central POMs; AAR SHA-256 in the decision doc | WATCH: community binding, on-device behaviour UNVERIFIED. FreeType must be taken under the FTL (not GPL-2.0-only) for GPLv3 compatibility (UNVERIFIED which notice the binary carries) |
| **ML Kit Text Recognition (bundled)** `com.google.mlkit:text-recognition` (+ `-chinese`, `-devanagari`, `-japanese`, `-korean`, optional) | 16.0.1 | **`play` only** (`playImplementation`) | **ML Kit Terms of Service** (POM). Proprietary; no reverse engineering/extraction of models; SDK may contact Google servers and sends usage metrics (audit section B) | POM + Google Maven metadata | **FLAG: proprietary.** Allowed only under our section 7 additional permission (finalized 2026-11-29). **F-Droid will not accept it**: F-Droid forbids Google Play Services, Firebase and proprietary SDKs. Disclose in the privacy statement |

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
| Tesseract, Leptonica, Tesseract4Android, libpng (zlib-style), libjpeg (IJG), PDFium, PdfiumAndroid, ONNX Runtime, PP-OCR, Kotlin libs | Apache-2.0 / BSD / MIT / IJG / PNG licence | Yes (Apache-2.0 is GPL-3 compatible, **not** GPL-2-only compatible) | Yes | Yes | attribution + NOTICE files |
| Modules outside `:ocr` (not checked by Lens) | e.g. Piper `piper1-gpl` (GPL-3.0), espeak-ng (GPL-3.0-or-later), libmobi (LGPL-3.0) — from general knowledge, UNVERIFIED | Yes | **No for GPL ones** (same reason as MuPDF) | Yes | **Owners of the TTS/reader modules must check this.** A GPL phonemiser in the `play` APK alongside ML Kit breaks the plan |

**GPL dependency check for `:ocr` (2026-11-27):** the `:ocr` runtime classpath in both flavors contains **no**
GPL/AGPL/LGPL library: coroutines, serialization, Tesseract4Android (+ bundled C libraries), PdfiumAndroid 2.0.3 (+ api, core, Guava) and, in `play` only, ML Kit and its Google dependencies. Bundled C code inside PDFium (FreeType's
dual FTL/GPL-2.0 licence) needs confirmation that it is used under the FTL (UNVERIFIED).

## F. F-Droid (the `free` flavor)

Sources read 2026-11-27 (America/New_York). Not legal advice. Playwright could not be used (the box browser was already
in use by another agent); SearXNG was up but general-web results were unusable; the facts below are from primary
sources fetched directly (fdroidserver, fdroiddata, Inclusion Policy, GitLab issues/MRs).

### F.1 Policy and what `fdroid scanner` actually flags

Inclusion Policy (https://f-droid.org/docs/Inclusion_Policy/, read 2026-11-27):
* "All binary dependencies including JAR files must originate either from source compilation or Debian repository
  downloads. Prebuilt binaries should only come from authorized trusted sources."
* "Applications can download prebuilt FLOSS binaries with specific conditions from trusted Maven repositories"
  (Maven Central, Google Maven, OSS Sonatype, OSS JFrog, JitPack.io, Clojars). "Those binaries must still be freely
  licensed, simply being included in one of those repositories is not enough."
* Google Play Services, Firebase, Crashlytics and proprietary ad/tracking SDKs are forbidden; a FLOSS build flavour
  is required. → our `free` flavor (Gradle graph check passed, section 0).

`fdroidserver/scanner.py` (`scan_source`, `scan_binary`), read from
https://gitlab.com/fdroid/fdroidserver/-/raw/master/fdroidserver/scanner.py
(GitHub path history: commit `380d986c60271b666081b2f625e91d37b4a9ae89`, 2026-11-10, "scanner: also check ivy").
Live SUSS signatures: https://fdroid.gitlab.io/fdroid-suss/suss.json (104 signatures, fetched 2026-11-27). **None**
mention pdfium, libpdfium, PdfiumAndroid or `io.legere`.

What the scanner does, from the code (re-read 2026-11-29 from the same `scanner.py` on fdroidserver master):
* `scan_source` walks the **checked-out source tree** (after `prebuild`, before the main Gradle/`build` step), including
  git submodule checkouts. The only directories it skips by name are `.git` and `.hg`. There is **no** built-in way to
  exclude a path that lives inside a submodule without a recipe field: `handleproblem` only consults `scanignore`,
  `scandelete`, or a warning-only match if the relative path contains `src/test` or `/test/` (Build Metadata Reference,
  `scanignore` / `scandelete`, https://f-droid.org/docs/Build_Metadata_Reference/, read 2026-11-29).
* A file whose name ends in `.zip` is a fatal **"ZIP file archive"** problem (same `scan_source` loop). `.so` / `.aar` /
  `.jar` / `.a` are likewise fatal unless `scanignore` / `scandelete` applies (or the path looks like a test). It also rejects
  Gradle `maven { url }` values outside the trusted-repo list (Maven Central is listed as `repo1.maven.org/maven2`
  and `maven.google.com`). It does **not** unpack Gradle/Maven-cache AARs, and it does not look inside a dependency
  that is only downloaded during the later `build` phase.
* `scan_binary` (the built APK) runs `dexdump` and matches class names against SUSS; it also rejects extra APK
  signing blocks and a `debuggable` flag. It does **not** inspect `lib/**/*.so` in the APK.

**Leptonica fuzzing ZIPs (Gauge F-Droid dry run, 2026-11-29, P2).** The only versioned `scan_source` hits in this
repo were three seed-corpus ZIP files in the in-tree Leptonica 1.85.0 copy that ships inside Tesseract4Android
4.9.0 (`third_party/Tesseract4Android/tesseract4android/src/main/cpp/leptonica/src/prog/fuzzing/`, upstream commit
`15c534717b1cb58261b58d4e4c1200c7f81f668c`; Leptonica is not a nested git submodule). Our Android CMake
(`leptonica/CMakeLists.txt`) GLOBs only `src/src/*.c` / `*.h`; upstream Leptonica CMake adds `prog/` only when
`BUILD_PROG` is on, and `prog/CMakeLists.txt` does not mention `fuzzing`. No `:ocr` test references those files.
Because submodule content cannot be deleted without a fork, the tree is now a **vendored, pruned copy** of that
commit, with only the documented removals in `VENDOR.txt` excluded (`scripts/vendor-tesseract4android.sh`,
checked by `scripts/check-vendor-tesseract4android.sh`): the three ZIPs, and the unused
`gradle/wrapper/gradle-wrapper.jar`. Our build drives `:tesseract4android` with the repo-root / verify Gradle, not
the vendored wrapper. A user-owned GitHub fork with those files removed was considered and not done (it would
need a push that has not been approved). `fdroidserver` 2.4.6 `scan_source` over a git-archive of the versioned
tree: 3 fatal ZIP hits before the prune, 0 after. The scanner always auto-removes `gradle-wrapper.jar`, `gradlew`
and `gradlew.bat` via `removeproblem` (INFO, return 0) and does not count them as fatals; the wrapper jar is
still dropped from the vendored tree so the recipe needs no `rm:`, `scandelete:` or `scanignore:` line for any of
these files. `gradlew` and `gradlew.bat` are left in the tree.

Consequence for `io.legere:pdfiumandroid:2.0.3` from Maven Central: the automated scanner will **not** flag the
`libpdfium.so` inside that AAR, because Gradle fetches it at build time, after `scan_source`, and `scan_binary`
does not look at native libraries. That is not the same as "a reviewer will accept it."

### F.2 What shipped F-Droid apps actually do with PDFium

fdroiddata was read from a sparse clone at commit `0b60898f4ad4679b996248a9d683f77e397fd1bd`
(2026-11-27 12:30:57 UTC = 07:30 EST). Metadata URLs below are `https://gitlab.com/fdroid/fdroiddata/-/blob/master/metadata/<file>`.
A content search of `metadata/` and `srclibs/` found **no** `io.legere` and **no** app that depends on
PdfiumAndroid / PdfiumAndroidKt as a Maven artifact.

Apps that ship PDFium all **build it from source** in the `build:` phase (after the scan), usually via the
`pdfium-binaries` or `ynkfish-PdfiumAndroid` srclib, or an upstream script using depot_tools / GN / Ninja:

| App | Metadata | What I read in the latest build block |
|---|---|---|
| **Saber** | `com.adilhanney.saber.yml` | `./patches/post/disable_prebuilt_pdfium.sh` then `./scripts/build_pdfium.sh` (arm / arm64 / x64), NDK r28c. History: issue [#3926](https://gitlab.com/fdroid/fdroiddata/-/issues/3926) "Prebuilt libpdfium in Saber" (closed 2026-05-24 12:05 EDT). The author wrote that v1.33.3 was "blocked because of a prebuilt libpdfium.so" after a download was moved into `prebuild` (so the scanner saw it), that they had used the prebuilt before, and that they were "trying to build libpdfium from source as requested." Maintainer comments were not readable (GitLab notes API 401). The issue was closed by merging [MR !38937](https://gitlab.com/fdroid/fdroiddata/-/merge_requests/38937) ("Update Saber to v1.34.1, build pdfium from source", merged 2026-05-24 12:05 EDT), which "Closes" #3926. |
| **MJ PDF** | `com.gitlab.mudlej.MjPdfReader.yml` | `python3 build_dependencies.py --pdfium from-source --abi <abi>`, NDK r28c, four ABI-split APKs. [MR !45569](https://gitlab.com/fdroid/fdroiddata/-/merge_requests/45569) (merged 2026-08-16 23:40 EDT) says this "follows the from-source PDFium build approach accepted for Saber in !38937," and that PDFium is "fetched with depot_tools/gclient and compiled with GN and Ninja." |
| **PlainApp** | `com.ismartcoding.plain.yml` | srclib `ynkfish-PdfiumAndroid@e78b5da4…`, `NDK_ROOT=$$NDK$$ BUILD_ARCHS=<abi> bash build.sh`, then `gradle assembleRelease` and the AAR is copied into `lib/libs`. `scandelete: lib/libs`. NDK r28c. The srclib (`srclibs/ynkfish-PdfiumAndroid.yml`) is https://github.com/ynkfish/PdfiumAndroid and runs `Prepare: rm -rf jni/lib/*/*.so` (prebuilt natives in that tree are deleted before the build). |
| **Butterfly** | `dev.linwood.butterfly.yml` | srclib `pdfium-binaries@chromium/8125`; the pdfrx/pdfium_dart hook is patched so it no longer downloads GitHub release tarballs; `./build.sh -b "$PDFium_BRANCH" android {arm,arm64,x64}` in `build:`. NDK r28c. |
| **Wispar** | `app.wispar.wispar.yml` | same pattern, `pdfium-binaries@chromium/7811`, NDK r27. |
| **AxiChat** | `im.axi.axichat.yml` | same pattern, `pdfium-binaries@chromium/7520`; only `android arm64` is actually compiled, then the tarball is copied to the other ABI names. NDK 28.2.13676358. |

`srclibs/pdfium-binaries.yml` is https://github.com/bblanchon/pdfium-binaries (the standard Chromium PDFium
build scripts). GitHub release tarballs from that project are **not** a trusted Maven repo; every recipe above
patches out the download and rebuilds in `build:`.

PDF readers that do **not** use PDFium (they use MuPDF, built from source):

| App | Metadata | Engine in the latest recipe |
|---|---|---|
| **Librera** | `com.foobnix.pro.pdf.reader.yml` | srclib `MuPDF@1.28.5`, `Builder/link_to_mupdf_1.28.5.sh`, NDK r29, `gradle: fdroid` |
| **Orion Viewer** | `universe.constellation.orion.viewer.yml` | `gradle -b thirdparty_build.gradle downloadAndPatchDjvu downloadAndMakeMupdf`; `scandelete: nativeLibs`; NDK 23.2.8568313 |
| **MuPDF viewer** | `com.artifex.mupdf.viewer.app.yml` | `submodules: true`, `sed` deletes `maven.ghostscript.com`, `make -C ../jni/libmupdf generate`, NDK r28c |
| **Document Viewer** | `org.sufficientlysecure.viewer.yml` | MuPDF via `./init.sh` + `buildjni: yes`, NDK r16b. **Archived** (`ArchivePolicy: 0`); Anti-Feature KnownVuln (MuPDF 1.11); "No longer maintained" |
| **KOReader** | `org.koreader.launcher.fdroid.yml` | `./kodev release android-*`, `submodules: true`, NDK r23c. The metadata does not mention PDFium |

**Not in fdroiddata** (raw metadata 404 on 2026-11-27): `app.grapheneos.pdfviewer`, `org.grapheneos.pdfviewer`,
`com.gsnathan.pdfviewer` (Pdf Viewer Plus). I did not find another id for those apps. Their engines are therefore
**not evidenced** from F-Droid metadata. No Readium-based reader in fdroiddata was found to mention PDFium.

### F.3 Options for our `free` flavor

Our text-layer probe (`PdfTextProbeFactory` / `PdfTextApi`) already has three backends: `PdfRenderer.Page.getTextContents()`
on API 35+, `PdfRendererPreV` on API 31–34 with S Extensions ≥ 13, and Pdfium otherwise (API 26–30, and 31–34 without
the extension). Rendering for OCR always uses the platform `PdfRenderer`. minSdk is 26.

**(a) Build PDFium (and a Java binding) from source**, via a fdroiddata `srclib` and a `build:` script, copying the
pattern accepted for Saber and MJ PDF (depot_tools / gclient, GN, Ninja) or the `pdfium-binaries` / `ynkfish-PdfiumAndroid`
scripts already in fdroiddata.

* Coverage: same as today on every API 26+ device (text-layer probe + skip-OCR on born-digital PDFs).
* Effort: **high**. Saber’s author described an offline Chromium build as difficult (the tree pulls its own NDK,
  depot_tools, and `third_party`). Once a script exists, CI is still heavy (per-ABI native builds; Butterfly runs
  `build.sh` three times). `io.legere:pdfiumandroid` has no documented “drop in a source-built `libpdfium.so`” hook
  (upstream README, read 2026-11-27, is Maven consumption only), so we would also need a packaging shim (replace the
  AAR’s JNI, or switch the `free` binding to ynkfish-PdfiumAndroid and adapt `PdfiumTextProbe` — a second API). First
  landing: on the order of days to a couple of weeks, plus ongoing Chromium/NDK churn. Not started.
* F-Droid fit: this is the approach reviewers have accepted for PDFium.

**(b) No PDFium in `free`. Use the platform text APIs, OCR everything else.** Move `io.legere:pdfiumandroid` to
`playImplementation` (it stays in `play`). In `free`, `PdfTextProbeFactory` uses `PdfRenderer` / `PdfRendererPreV` when
`PdfTextApi` says they exist, and otherwise treats the PDF as needing OCR (`PdfTextLayerGate.ocrAll` / no embedded-text
shortcut). **Not implemented yet** (today both flavors depend on the Maven AAR).

* Coverage at minSdk 26: **API 35+** — same text-layer probe as `play` (platform). **API 31–34 with S Extensions ≥ 13**
  — same, via `PdfRendererPreV`. **API 26–30, and 31–34 without that extension** — **no text extraction**; every page
  is OCRed, including born-digital PDFs that already have a text layer. That is slower and can be less accurate than
  reading the layer (our desktop Constitution pages were still ~14 % CER against GPO HTML even *with* a text layer,
  so OCR is not free). The official timing device (Galaxy S22) is API 31+ and *may* have the extension; that is
  UNVERIFIED on a unit.
* Effort: small (Gradle flavor dependency + factory fallback; the two platform probes already exist and have JVM
  tests for the API-level gate). One product behaviour to accept: older `free` devices OCR more.
* F-Droid fit: no prebuilt PDFium at all. Cleanest against both the scanner and the practice in F.2.

**(c) Other options found**

* **(c1) Keep Maven Central PdfiumAndroid in `free`.** Policy letter allows a prebuilt FLOSS AAR from Maven Central;
  the scanner will not see the `.so`. There is **no** fdroiddata example of `io.legere:pdfiumandroid`, and Saber #3926
  shows a prebuilt `libpdfium.so` was a review blocker even when it had previously been downloaded after the scan.
  I would not count on this surviving a human review. Licence provenance of the bundled third-party code inside
  PDFium remains a gap (upstream PdfiumAndroidKt issue #54).
* **(c2) MuPDF from source, `free` only.** Common and well-trodden on F-Droid (Librera, Orion, the official viewer).
  Incompatible with `play` + ML Kit (AGPL; our section 7 permission cannot cover Artifex). We already decided against
  a flavor-specific PDF engine (two code paths). The MuPDF AAR repo (`maven.ghostscript.com`) is not trusted; F-Droid
  builds MuPDF from the git tree and even deletes that Maven URL (MuPDF viewer recipe).
* **(c3) OCR every PDF page in `free`, no text-layer probe at all.** Even simpler than (b), worse UX on API 35+
  devices that already have a platform text API.

### F.4 Recommendation (2026-11-27)

**Do (b) for `free`; keep PdfiumAndroid 2.0.3 from Maven Central in `play` only.**

Reason: F-Droid’s *practice* for PDFium is a from-source build (F.2), and a prebuilt `libpdfium.so` has already been
a documented inclusion blocker (Saber #3926). Option (a) is the review-proof way to keep text-layer coverage on API
26–34, but the cost is a Chromium/GN pipeline and a packaging shim we do not have. Option (b) uses code we already
ship, adds no prebuilt native library to `free`, and keeps full text-layer extraction on API 35+ and on 31–34 devices
with S Extensions 13. The gap is older devices; that is acceptable unless product later requires born-digital
text-layer detection on API 26–34 in `free`, in which case do (a).

Do **not** ship MuPDF in `play`. Do **not** treat Maven Central PdfiumAndroid as a settled F-Droid yes.

**Code follow-up (implemented 2026-11-27):** `io.legere:pdfiumandroid:2.0.3` is `playImplementation` only;
`PdfiumTextProbe` / `PdfiumText` live in `src/play`. In `free`, `PdfTextProbeFactory` tries `PdfRenderer` (API 35+),
then `PdfRendererPreV` (API 31–34 with S Extensions 13, checked at runtime), then `NoEmbeddedTextProbe` (empty text
so the page is OCRed). `scripts/check-free-classpath.sh` bans `io.legere` and any pdfium artifact or `.so` in `free`,
with a positive control that `play` contains them.

### F.5 Status of the other binaries, and the draft recipe

| Component | How it should enter `free` | F-Droid rule |
|---|---|---|
| **Tesseract4Android 4.9.0** | Compiled from the vendored, pruned tree by `:tesseract4android` (NDK r27d + CMake), both flavors. Prebuilt AAR removed. | "from source compilation." Build verified on the box 2026-11-27 (Gradle 9.9.2, AGP 9.5.3, NDK r27d, CMake 3.31.6). Not verified: F-Droid’s build server, `fdroid build`/`scanner`, a device run |
| **PdfiumAndroid** | **`play` only** (Maven Central 2.0.3). **`free`: not included** (recommendation F.4). | See F.3–F.4 |
| kotlinx, androidx.annotation, androidx.core:core-ktx, Guava | Maven Central / Google Maven. `androidx.annotation` 1.3.0 in `:tesseract4android` (upstream pin); 1.9.1 in `:ocr` (`RequiresApi` / `RequiresExtension`, Apache-2.0). `androidx.core:core-ktx` 1.19.1 in `:ocr` both flavors (`Bitmap.scale` / UseKtx, Apache-2.0). Guava 33.6.0-android is a PdfiumAndroid runtime dep and is **in `play` only** after the split (verified on `freeDebugRuntimeClasspath` / `playDebugRuntimeClasspath`, 2026-11-27) | allowed |
| `eng.traineddata` | asset, Apache-2.0 | freely licensed asset |
| ML Kit | never in `free` | forbidden |
| MuPDF | not used | would need a source build; `maven.ghostscript.com` is not trusted |

**Draft F-Droid recipe fields (UNVERIFIED, never run through `fdroid build`):** no `submodules:` (Tesseract sources are vendored); **`ndk: r27d`**
(the metadata reference accepts `r27d` or `27.3.13750724`; Jojo: r27d can be pinned. Whether the build server offers
r27d is still unverified); `gradle: free`; `gradleprops: ocr.cmake.version=3.22.1` only if the server lacks CMake
3.31.6 (the Tesseract module honours `-Pocr.ndk.version`, `-Pocr.cmake.version`, `-Pocr.abis`). No `scanignore` for
PDFium (it must not be in the `free` tree or the `free` dependency graph). `scanignore` should not be needed at all
Pdfium is play-only (the only binary-looking asset in `free` is `eng.traineddata`, a data file). No `pdfium-binaries` /
`ynkfish-PdfiumAndroid` srclib unless we later do (a).

## G. Notices screen / attribution (to do, not done)
Generate the in-app notices from this ledger per flavor (the `free` list must not mention ML Kit as included). The
plain-language text for the exception is in `docs/GPL_EXCEPTION.md` section 2. The GPL-3.0 text and the Apache-2.0 / BSD NOTICE files of Tesseract, Leptonica and (in `play` only) PDFium must be shipped. IJG (libjpeg) requires the 'based in part on the work of the Independent JPEG Group' sentence (section A).

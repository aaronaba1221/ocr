# Vendored Tesseract4Android 4.9.0

Pinned, JitPack-free copy of `cz.adaptech.tesseract4android:tesseract4android:4.9.0` (standard single-thread variant).
Do not add `https://jitpack.io` to the project repositories.

| | |
|---|---|
| Artifact | `cz/adaptech/tesseract4android/tesseract4android/4.9.0/tesseract4android-4.9.0.aar` (12,848,454 bytes) + `.pom` (standard Maven layout, so Gradle resolves it as a normal `implementation` dependency) |
| SHA-256 | `bce5d6413a1a5ae3d7240033fbbc851ba3217d0a08d9769400e17a077f42cb2a` |
| POM SHA-256 | `be3268bbfdc6755b23e4edcf2395fa70a253820caad8f5af5dafd679961be1c2` |
| Downloaded from | `https://jitpack.io/cz/adaptech/tesseract4android/tesseract4android/4.9.0/tesseract4android-4.9.0.aar` (one-time fetch, 2026-11-27; HTTP 200, `Last-Modified: Thu, 05 Feb 2026 18:41:38 GMT`) |
| Licence | Apache-2.0 (GitHub `spdx_id`; the POM has no `<licenses>` element). Bundles Tesseract 5.5.1 (Apache-2.0), Leptonica 1.85.0 (BSD-2-style), libjpeg v9f, libpng 1.6.48 (those two licence texts not re-read here; see `/workspace/ocr-bench/licenses/LICENSE_AUDIT.md`). |
| Check | `:ocr/build.gradle.kts` verifies the AAR SHA-256 at configuration time against `SHA256SUMS`; `sha256sum -c vendor/maven/SHA256SUMS` run from the `ocr/` directory checks both files (passes 2026-11-27). |
| Repository | `settings-snippet.gradle.kts` declares this directory as an `exclusiveContent` Maven repo for group `cz.adaptech.tesseract4android` only (Gradle resolution UNVERIFIED: never run). |

The `-openmp` variant is not vendored (S22 thread-cap policy: prefer the single-thread artifact until a thermal test exists).

**F-Droid:** a prebuilt AAR committed to the source tree is likely to be rejected by F-Droid's scanner (binaries must be built from source or come from a trusted repo such as Maven Central or JitPack). For the `free` flavor the F-Droid recipe may need to build Tesseract4Android from source, or fetch this exact version from JitPack. Open question; see `../../LICENSES.md` section F.

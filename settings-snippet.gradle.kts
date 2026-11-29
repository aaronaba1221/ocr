// :ocr/settings-snippet.gradle.kts  (merge into the app's settings.gradle.kts; not a runnable file on its own)
//
// Tesseract4Android is BUILT FROM SOURCE (vendored ocr/third_party/Tesseract4Android, tag 4.9.0,
// scripts/vendor-tesseract4android.sh) by the Gradle module
// :tesseract4android (ocr/native/tesseract4android) for BOTH flavors. No vendored AAR, no JitPack, no file repository.
// After cloning: Tesseract sources are already in ocr/third_party/Tesseract4Android (no submodule init).
// Verified on the box 2026-11-27 with Gradle 9.9.2 + AGP 9.5.3 + NDK r27d + CMake 3.31.6 (see README, "Gradle build").
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        // no jitpack.io, no file/maven-local repositories
    }
}
include(":ocr")
project(":ocr").projectDir = file("ocr")
include(":tesseract4android")
project(":tesseract4android").projectDir = file("ocr/native/tesseract4android")
// Consider Gradle dependency verification (gradle/verification-metadata.xml, `--write-verification-metadata sha256`).

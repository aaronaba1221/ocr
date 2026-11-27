// :ocr/settings-snippet.gradle.kts  (merge into the app's settings.gradle.kts; not a runnable file on its own)
//
// Tesseract4Android is BUILT FROM SOURCE (git submodule ocr/third_party/Tesseract4Android, tag 4.9.0) by the Gradle module
// :tesseract4android (ocr/native/tesseract4android) for BOTH flavors. No vendored AAR, no JitPack, no file repository.
// After cloning the app repo:  git submodule update --init --recursive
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

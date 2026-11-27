// :ocr/settings-snippet.gradle.kts  (merge into the app's settings.gradle.kts; not a runnable file on its own)
//
// Tesseract4Android is vendored as a file-based Maven repository at ocr/vendor/maven/ (Apache-2.0 AAR + POM, SHA-256
// pinned in vendor/maven/SHA256SUMS and re-checked in :ocr/build.gradle.kts). Do NOT add jitpack.io. The vendored repo
// is content-filtered so it can only serve cz.adaptech.tesseract4android, and that group is excluded everywhere else.
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        exclusiveContent {
            forRepository {
                maven {
                    name = "vendoredTesseract4Android"
                    url = uri("ocr/vendor/maven")
                    // The POM carries Gradle's "published-with-gradle-metadata" marker but no .module file is vendored:
                    // resolve from the POM only.
                    metadataSources { mavenPom(); artifact() }
                }
            }
            filter { includeGroup("cz.adaptech.tesseract4android") }
        }
        google()
        mavenCentral()
        // no jitpack.io
    }
}
include(":ocr")
// UNVERIFIED: never run through Gradle on the box (no Android SDK). Also consider Gradle dependency verification
// (gradle/verification-metadata.xml, `--write-verification-metadata sha256`) once a real build exists.

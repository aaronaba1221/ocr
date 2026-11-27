// :ocr/build.gradle.kts
//
// NOT EXECUTED: there is no Android SDK or AGP on the build box, so this file has never been run through Gradle. The Kotlin
// sources under src/main and src/test were compile-checked / unit-tested separately with kotlinc and the JUnit console
// launcher (see README.md "What was and was not verified"). Expect first-sync fixes.
//
// FLAVORS (user decision 2026-11-27: ship on Google Play AND F-Droid): dimension "distribution" = play | free.
//   play: ML Kit (proprietary, bundled) under the app's GPLv3 section 7 additional permission; Tesseract is engine of record.
//   free: NO Google SDKs (no ML Kit, no com.google.android.gms, no Firebase). Tesseract is the full OCR path.
//   ML Kit code lives in src/play only; scripts/check-free-classpath.sh verifies the free graph (UNVERIFIED until run with an SDK).
//
// AGP 9 has built-in Kotlin: only com.android.library and the serialization plugin are applied (no kotlin.android).
// Version catalog entries: gradle/libs.versions.toml (merge into the root catalog; accessors below assume the merged names).

plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.serialization)
}

// ML Kit script recognizers beyond Latin are ~11 MB of native code each (measured for Latin: libmlkit_google_ocr_pipeline.so
// 11.1 MB arm64, see LICENSES.md), so they are opt-in:  gradle.properties -> ocr.mlkit.scripts=latin,devanagari,chinese
// (Latin is always on). Scripts not selected are compileOnly: the code compiles, MlKitOcrEngine never creates them
// (enabledScripts comes from BuildConfig.MLKIT_SCRIPTS via MlKitScript.parseVariants), R8 keeps quiet via consumer-rules.pro.
private val knownScripts = listOf("latin", "chinese", "devanagari", "japanese", "korean")
private val selectedScripts: Set<String> = (providers.gradleProperty("ocr.mlkit.scripts").orNull ?: "latin")
    .split(',').map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet() + "latin"

private val unknownScripts = selectedScripts - knownScripts.toSet()
check(unknownScripts.isEmpty()) { "ocr.mlkit.scripts has unknown entries $unknownScripts; known: $knownScripts" }

android {
    namespace = "app.ebook.ocr"
    compileSdk = libs.versions.compileSdk.get().toInt()

    defaultConfig {
        minSdk = libs.versions.minSdk.get().toInt()
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        consumerProguardFiles("consumer-rules.pro")
        buildConfigField("String", "TESSERACT4ANDROID_VERSION", "\"${libs.versions.tesseract4android.get()}\"")
    }

    flavorDimensions += "distribution"
    productFlavors {
        create("play") {
            dimension = "distribution"
            buildConfigField("String", "DISTRIBUTION", "\"play\"")
            buildConfigField("String", "MLKIT_SCRIPTS", "\"${knownScripts.filter { it in selectedScripts }.joinToString(",")}\"")
            buildConfigField("String", "MLKIT_VERSION", "\"${libs.versions.mlkitTextRecognition.get()}\"")
        }
        create("free") {
            dimension = "distribution"
            buildConfigField("String", "DISTRIBUTION", "\"free\"")
        }
    }

    buildFeatures { buildConfig = true }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    // tessdata_fast eng.traineddata IS bundled (src/main/assets/tessdata, both flavors, 4.1 MB) and copied to
    // filesDir on first use by TessDataInstaller (SHA-256 pinned in TessData.kt). Stored uncompressed.
    androidResources { noCompress += "traineddata" }

    testOptions {
        unitTests.all { it.useJUnitPlatform() }
    }
}

kotlin {
    jvmToolchain(17) // UNVERIFIED: the JDK AGP 9.5.3 requires/accepts was not looked up; the box compiled with --jvm-target 17.
    compilerOptions {
        // Explicit API is deliberately NOT enabled: this module is internal to the app.
        allWarningsAsErrors.set(false)
        freeCompilerArgs.addAll("-opt-in=kotlinx.serialization.ExperimentalSerializationApi")
    }
}

// Tesseract4Android is vendored as a file-based Maven repo (vendor/maven, declared in settings-snippet.gradle.kts with
// content filtering to cz.adaptech.tesseract4android only). A library module cannot depend on a local .aar via files()
// when it is itself packaged as an AAR (AGP rejects direct local AAR dependencies), hence the repo layout.
// SHA-256 pinned below and re-checked at configuration time (JitPack is not a project repository).
private val tesseractAar = file("vendor/maven/cz/adaptech/tesseract4android/tesseract4android/4.9.0/tesseract4android-4.9.0.aar")
private val tesseractAarSha256 = "bce5d6413a1a5ae3d7240033fbbc851ba3217d0a08d9769400e17a077f42cb2a"
check(tesseractAar.isFile) { "Missing vendored Tesseract4Android AAR at ${tesseractAar.path}. See vendor/maven/README.md." }
private val tesseractAarActualSha256: String = java.security.MessageDigest.getInstance("SHA-256")
    .digest(tesseractAar.readBytes())
    .joinToString("") { "%02x".format(it) }
check(tesseractAarActualSha256 == tesseractAarSha256) {
    "Tesseract4Android AAR sha256 mismatch: got $tesseractAarActualSha256 expected $tesseractAarSha256"
}

dependencies {
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.serialization.json)

    // --- ML Kit Text Recognition v2, BUNDLED ONLY, PLAY FLAVOR ONLY ------------------------------------------------------------
    // Proprietary SDK (ML Kit APIs Terms of Service), linked under the GPLv3 section 7 additional permission (DRAFT).
    // Never `implementation`: that would put ML Kit into the free flavor. Unbundled Play-services artifacts must not be added.
    "playImplementation"(libs.ocr.mlkit.latin)
    fun script(name: String, dep: Provider<MinimalExternalModuleDependency>) {
        if (name in selectedScripts) "playImplementation"(dep) else "playCompileOnly"(dep)
    }
    script("chinese", libs.ocr.mlkit.chinese)
    script("devanagari", libs.ocr.mlkit.devanagari)
    script("japanese", libs.ocr.mlkit.japanese)
    script("korean", libs.ocr.mlkit.korean)

    // --- Tesseract4Android (Apache-2.0), VENDORED, both flavors (engine of record; the full path in `free`) ------------------
    // Resolved only from vendor/maven (settings-snippet.gradle.kts); SHA-256 verified above. Pulls androidx.annotation 1.3.0.
    implementation(libs.ocr.tesseract4android)

    // --- Fallback engine #2: PaddleOCR PP-OCRv5 via ONNX Runtime (MIT) -- NOT WIRED YET (PaddleOcrEngine is a stub). ---------
    // compileOnly(libs.ocr.onnxruntime.android)   // AAR is 59.3 MB (audit, 2026-11-27); wire only if the corpus shows a need.

    // --- PDF text-layer probe fallback (API 26-30, and 31-34 without S Extensions 13) ----------------------------------------
    // Apache-2.0, Maven Central; ALPHA (3.0.4-alpha01). Needed by PdfiumTextProbe. Flag in LICENSES.md.
    implementation(libs.ocr.pdfiumandroid)

    // WorkManager workers live in :app / :library next to the job scheduler; :ocr only exposes pure suspend APIs (DESIGN.md 2.6).

    // --- JVM unit tests ---------------------------------------------------------------------------------------------------------
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
    testImplementation(libs.kotlinx.coroutines.test)

    // --- Flavor-specific JVM tests live in src/testPlay and src/testFree (AGP picks them up per variant). --------------------

    // --- Instrumented tests (device) --------------------------------------------------------------------------------------------
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.core)
    androidTestImplementation(libs.kotlinx.coroutines.test)
    // JUnit 4 is what AndroidJUnitRunner drives (androidx.test.ext:junit brings junit:junit 4.x transitively).
}

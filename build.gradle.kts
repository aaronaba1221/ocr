// :ocr/build.gradle.kts
//
// BUILD STATUS (2026-11-27): this module and :tesseract4android were built through a real Gradle 9.9.2 + AGP 9.5.3 + NDK r27d
// run (scripts/gradle-verify.sh, throw-away root that includes just these two modules): compile of both flavors incl. androidTest
// sources, 99 (free) / 100 (play) JVM unit tests, free-classpath graph + resolved-file check (no io.legere / pdfium in free; play positive control), native AAR (arm64 in the last run). NOT verified: inside the
// real app project (root build, :app, signing), R8/minify, any device run. Kotlin sources are also compiled with kotlinc by
// scripts/run-jvm-tests.sh (no Gradle needed).
//
// FLAVORS (user decision 2026-11-27: ship on Google Play AND F-Droid): dimension "distribution" = play | free.
//   play: ML Kit (proprietary, bundled) under the app's GPLv3 section 7 additional permission; Tesseract is engine of record;
//         PdfiumAndroid 2.0.3 is playImplementation only (src/play).
//   free: NO Google SDKs (no ML Kit, no com.google.android.gms, no Firebase). Tesseract is the full OCR path. No Pdfium
//         (platform text APIs, else NoEmbeddedTextProbe / OCR).
//   ML Kit and Pdfium code live in src/play only; scripts/check-free-classpath.sh verifies the free graph (Google + io.legere / pdfium).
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

// compileSdk: accept "37", "37.0", "37.2" and optional catalog compileSdkMinor (the app uses 37 + minor 2).
// PdfiumAndroid 2.0.3 aar-metadata: minCompileSdk=37, minCompileMinorSdk=0 (read 2026-11-27). Keep in sync in
// :ocr and :tesseract4android (an applied script cannot see the AGP DSL on its classpath).
fun Project.applyOcrCompileSdkTo(android: com.android.build.api.dsl.LibraryExtension) {
    val catalog = extensions.getByType<org.gradle.api.artifacts.VersionCatalogsExtension>().named("libs")
    val raw = catalog.findVersion("compileSdk").orElseThrow { error("libs.versions.compileSdk is missing") }.requiredVersion.trim()
    val stripped = raw.removePrefix("android-")
    val parts = stripped.split('.')
    val major = parts[0].toIntOrNull() ?: error("compileSdk '$raw' is not a valid API level (want 37, 37.0, 37.2, ...)")
    val minorFromRaw = parts.getOrNull(1)?.toIntOrNull()
    val minorFromCatalog = catalog.findVersion("compileSdkMinor").orElse(null)?.requiredVersion?.trim()?.toIntOrNull()
    val minor = minorFromRaw ?: minorFromCatalog
    val pdfiumMin = 37
    check(major >= pdfiumMin) {
        "compileSdk $raw (major $major) is below PdfiumAndroid 2.0.3's minimum compileSdk $pdfiumMin. Raise compileSdk."
    }
    android.apply {
        if (minor != null) {
            compileSdk { version = release(major) { minorApiLevel = minor } }
        } else {
            compileSdk { version = release(major) }
        }
    }
}

android {
    namespace = "app.ebook.ocr"
    applyOcrCompileSdkTo(this)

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
        unitTests.all {
            it.useJUnitPlatform()
            // Optional bench tree for benchParity / pre-split pin tests. Unset -> those tests
            // are skipped (Assume), so CI and F-Droid do not depend on a box path.
            val bench = providers.gradleProperty("ocr.benchDir")
                .orElse(providers.environmentVariable("OCR_BENCH_DIR"))
                .orNull
            if (!bench.isNullOrBlank()) {
                it.systemProperty("ocr.bench.dir", bench)
            }
        }
    }

    // Device-run only: -Pocr.androidTestAbis=arm64-v8a drops other ABIs (armeabi-v7a / x86 /
    // x86_64 from play's Maven Pdfium / ML Kit AARs) from this Gradle invocation's packaging
    // so the androidTest APK is small enough to copy. Do not set this property when publishing
    // the library AAR. Package name is unchanged (app.ebook.ocr.test).
    val androidTestAbis = providers.gradleProperty("ocr.androidTestAbis").orNull
        ?.split(',')
        ?.map { it.trim() }
        ?.filter { it.isNotEmpty() }
        .orEmpty()
    if (androidTestAbis.isNotEmpty()) {
        val drop = listOf("armeabi", "armeabi-v7a", "x86", "x86_64", "arm64-v8a", "riscv64")
            .filter { it !in androidTestAbis }
        packaging {
            jniLibs {
                drop.forEach { abi -> excludes += "lib/$abi/**" }
            }
        }
    }
}

kotlin {
    // jvmTarget instead of jvmToolchain(17): works with any JDK >= 17 (no toolchain auto-provisioning needed, e.g. on the F-Droid build server).
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        // Explicit API is deliberately NOT enabled: this module is internal to the app.
        allWarningsAsErrors.set(false)
        freeCompilerArgs.addAll("-opt-in=kotlinx.serialization.ExperimentalSerializationApi")
    }
}

dependencies {
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.serialization.json)
    // RequiresApi / RequiresExtension for the PDF text-API lint gate. 1.9.1 is already in the box Gradle cache;
    // Apache-2.0. Not used by :tesseract4android (that module stays on upstream's 1.3.0).
    implementation(libs.androidx.annotation)
    // Bitmap.scale and other Android KTX graphics helpers (PreSplitRecognizer). Apache-2.0. Both flavors.
    implementation(libs.androidx.core.ktx)

    // --- ML Kit Text Recognition v2, BUNDLED ONLY, PLAY FLAVOR ONLY ------------------------------------------------------------
    // Proprietary SDK (ML Kit APIs Terms of Service), linked under the GPLv3 section 7 additional permission (docs/GPL_EXCEPTION.md, finalized 2026-11-29).
    // Never `implementation`: that would put ML Kit into the free flavor. Unbundled Play-services artifacts must not be added.
    "playImplementation"(libs.ocr.mlkit.latin)
    fun script(name: String, dep: Provider<MinimalExternalModuleDependency>) {
        if (name in selectedScripts) "playImplementation"(dep) else "playCompileOnly"(dep)
    }
    script("chinese", libs.ocr.mlkit.chinese)
    script("devanagari", libs.ocr.mlkit.devanagari)
    script("japanese", libs.ocr.mlkit.japanese)
    script("korean", libs.ocr.mlkit.korean)

    // --- Tesseract4Android (Apache-2.0), BUILT FROM SOURCE, both flavors (engine of record; the full path in `free`) ----------
    // Project :tesseract4android (native/tesseract4android) compiles the vendored third_party/Tesseract4Android (tag 4.9.0)
    // with the NDK/CMake. No prebuilt AAR (F-Droid). See that module's build file and LICENSES.md section F.
    implementation(project(":tesseract4android"))

    // --- Fallback engine #2: PaddleOCR PP-OCRv5 via ONNX Runtime (MIT) -- NOT WIRED YET (PaddleOcrEngine is a stub). ---------
    // compileOnly(libs.ocr.onnxruntime.android)   // AAR is 59.3 MB (audit, 2026-11-27); wire only if the corpus shows a need.

    // --- PDF text-layer probe fallback, PLAY ONLY (LICENSES.md §F.4) ----------------------------------------------------------
    // Apache-2.0, Maven Central; STABLE 2.0.3 (docs/PDFIUM_VERSION_DECISION.md). Never `implementation`: that would put
    // prebuilt libpdfium.so into the free / F-Droid artifact. free uses PdfRenderer / PdfRendererPreV, else NoEmbeddedTextProbe.
    "playImplementation"(libs.ocr.pdfiumandroid)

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

// Used by scripts/check-free-classpath.sh: print resolved files for a configuration, one absolute path per line.

// Used by scripts/check-free-classpath.sh: print resolved files for a configuration, one absolute path per line.
// AGP runtime classpaths have many artifact types (aar/jar/jni/res/...); an untyped view is ambiguous, so we
// request the types that can carry Java classes or native .so files.
tasks.register("ocrPrintResolvedFiles") {
    val cfgName = providers.gradleProperty("ocr.classpath")
    doLast {
        val name = cfgName.get()
        val cfg = configurations.findByName(name) ?: error("No configuration named $name")
        val artifactType = Attribute.of("artifactType", String::class.java)
        val types = listOf("aar", "jar", "android-jni", "jni", "android-jni-libs", "android-classes-jar")
        val seen = sortedSetOf<String>()
        for (type in types) {
            try {
                cfg.incoming.artifactView {
                    attributes { attribute(artifactType, type) }
                }.files.forEach { seen += it.absolutePath }
            } catch (_: Exception) {
                // type not applicable for this configuration
            }
        }
        seen.forEach { println(it) }
    }
}

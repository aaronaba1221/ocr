// :tesseract4android  --  Tesseract4Android 4.9.0 built FROM SOURCE for BOTH flavors (play and free).
//
// WHY: F-Droid rejects prebuilt AARs committed to the repo and does not accept JitPack binaries in the main repository
// (docs: https://f-droid.org/docs/Inclusion_Policy/, read 2026-11-27). One source build serves both flavors (single native
// code path, same Tesseract in play and free).
//
// SOURCES (no patches of the C/C++): vendored, pruned copy of third_party/Tesseract4Android, pinned to tag 4.9.0 = commit
//   15c534717b1cb58261b58d4e4c1200c7f81f668c (https://github.com/adaptech-cz/Tesseract4Android.git). Recreate with
//   scripts/vendor-tesseract4android.sh (excludes the documented removals in VENDOR.txt: the Leptonica fuzzing seed ZIPs and the unused gradle-wrapper.jar). The tree contains the JNI wrappers
//   and the C/C++ sources of Tesseract 5.5.1, Leptonica 1.85.0, libjpeg 9f and libpng 1.6.48 (not nested submodules). This module only
//   points AGP at them, with OUR AGP/NDK/CMake settings; upstream's own build.gradle (AGP 8.10.1, flavors standard/openmp)
//   is NOT used. Variant: "standard" (single-threaded), the same as the AAR that was vendored before.
//
// STATUS: see LICENSES.md section F / README "Tesseract4Android source build" for what was and was not verified.
// Needs: Android SDK platform, NDK r27d (27.3.13750724) and CMake 3.31.6 installed (properties below override).

plugins {
    alias(libs.plugins.android.library)
}

private val upstream = file("../../third_party/Tesseract4Android") // relative to this module dir (ocr/native/tesseract4android)
private val upstreamModule = File(upstream, "tesseract4android")
private val upstreamCmake = File(upstreamModule, "src/main/cpp/CMakeLists.txt")

check(upstreamCmake.isFile) {
    "Tesseract4Android sources are missing at ${upstream.path}. Run: scripts/vendor-tesseract4android.sh"
}
// Guard against a wrong checkout (VENDOR.txt / the version line below pin the exact commit; this catches a swapped tree).
check(File(upstream, "build.gradle").readText().contains("tesseract4AndroidVersion = '${libs.versions.tesseract4android.get()}'")) {
    "third_party/Tesseract4Android is not at ${libs.versions.tesseract4android.get()} (expected commit 15c534717b1cb58261b58d4e4c1200c7f81f668c)"
}

// Toolchain pins. 27.3.13750724 = NDK r27d (source.properties on the box), CMake 3.31.6 = SDK package on the box.
// F-Droid / other machines may override: -Pocr.ndk.version=... -Pocr.cmake.version=3.22.1  (UNVERIFIED which NDK the F-Droid
// build server offers for the recipe; upstream itself pins NDK 27.2.12479018 + CMake 3.22.1).
private val ndkRev = providers.gradleProperty("ocr.ndk.version").orElse("27.3.13750724").get()
private val cmakeRev = providers.gradleProperty("ocr.cmake.version").orElse("3.31.6").get()
// ABIs to build/package. Default: all four upstream ABIs. Dev shortcut: -Pocr.abis=arm64-v8a
private val abis = providers.gradleProperty("ocr.abis").orElse("arm64-v8a,armeabi-v7a,x86_64,x86").get()
    .split(',').map { it.trim() }.filter { it.isNotEmpty() }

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
    // Same namespace as upstream: its TessBaseAPI.java imports cz.adaptech.tesseract4android.BuildConfig (uses BuildConfig.FLAVOR).
    namespace = "cz.adaptech.tesseract4android"
    applyOcrCompileSdkTo(this)
    ndkVersion = ndkRev

    defaultConfig {
        minSdk = libs.versions.minSdk.get().toInt()
        ndk { abiFilters += abis }
        // Upstream's flavor dimension (standard/openmp) makes AGP generate BuildConfig.FLAVOR; we build only "standard"
        // (single-threaded) without a flavor dimension, so supply the field ourselves (TessBaseAPI.getVersion path, line ~1025).
        buildConfigField("String", "FLAVOR", "\"standard\"")
        externalNativeBuild {
            cmake {
                // 16 KB page-size support: needed with NDK r27, default from r28 (upstream's own build does the same).
                // Release even for debug variants: a debug Tesseract is unusably slow (upstream does the same).
                // Reproducible .so: CMAKE_PROJECT_INCLUDE adds -Wl,--build-id=none and file/debug prefix maps
                // (native/tesseract4android/reproducible-flags.cmake). The submodule is not edited.
                val prefixRoots = listOf(
                    upstream.canonicalFile,
                    upstreamModule.canonicalFile,
                    File(upstreamModule, "src/main/cpp").canonicalFile,
                    projectDir.canonicalFile,
                    layout.buildDirectory.get().asFile.canonicalFile,
                    File(projectDir, ".cxx").canonicalFile,
                ).map { it.absolutePath }.distinct().sortedByDescending { it.length }
                arguments += listOf(
                    "-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON",
                    "-DCMAKE_BUILD_TYPE=Release",
                    "-DCMAKE_PROJECT_INCLUDE=${file("reproducible-flags.cmake").canonicalFile.absolutePath}",
                    "-DOCR_REPRO_PREFIX_ROOTS=${prefixRoots.joinToString("|")}",
                )
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = upstreamCmake
            version = cmakeRev
        }
    }

    sourceSets.getByName("main") {
        java.srcDir(File(upstreamModule, "src/main/java"))
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { buildConfig = true }
}

dependencies {
    // Upstream deliberately uses 1.3.0 (does not pull kotlin-stdlib). Apache-2.0, Google Maven.
    implementation(libs.androidx.annotation.legacy)
}

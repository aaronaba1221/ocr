// :tesseract4android  --  Tesseract4Android 4.9.0 built FROM SOURCE for BOTH flavors (play and free).
//
// WHY: F-Droid rejects prebuilt AARs committed to the repo and does not accept JitPack binaries in the main repository
// (docs: https://f-droid.org/docs/Inclusion_Policy/, read 2026-11-27). One source build serves both flavors (single native
// code path, same Tesseract in play and free).
//
// SOURCES (no patches, no copies): git submodule third_party/Tesseract4Android, pinned to tag 4.9.0 = commit
//   15c534717b1cb58261b58d4e4c1200c7f81f668c. It contains the JNI wrappers and the C/C++ sources of Tesseract 5.5.1,
//   Leptonica 1.85.0, libjpeg 9f and libpng 1.6.48 in-tree (not nested submodules, verified 2026-11-27). This module only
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
    "Tesseract4Android sources are missing at ${upstream.path}. Run: git submodule update --init third_party/Tesseract4Android"
}
// Guard against a wrong checkout (the gitlink pins the exact commit; this catches a manually swapped tree).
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

android {
    // Same namespace as upstream: its TessBaseAPI.java imports cz.adaptech.tesseract4android.BuildConfig (uses BuildConfig.FLAVOR).
    namespace = "cz.adaptech.tesseract4android"
    compileSdk = libs.versions.compileSdk.get().toInt()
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
                arguments += listOf("-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON", "-DCMAKE_BUILD_TYPE=Release")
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

// (h) Log the device fingerprint and SDK extension levels (S and R) for the S22 run.
package app.ebook.ocr

import android.os.Build
import android.os.ext.SdkExtensions
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DeviceEnvInstrumentedTest {
    @Test
    fun logsSdkExtensionLevelsAndFingerprint() {
        val sExt = if (Build.VERSION.SDK_INT >= 31) {
            SdkExtensions.getExtensionVersion(Build.VERSION_CODES.S)
        } else {
            -1
        }
        val rExt = if (Build.VERSION.SDK_INT >= 30) {
            SdkExtensions.getExtensionVersion(Build.VERSION_CODES.R)
        } else {
            -1
        }
        DeviceRunReporter.log(
            "DEVICE_ENV",
            "fingerprint" to Build.FINGERPRINT,
            "sdk" to Build.VERSION.SDK_INT,
            "release" to Build.VERSION.RELEASE,
            "model" to Build.MODEL,
            "device" to Build.DEVICE,
            "manufacturer" to Build.MANUFACTURER,
            "abis" to Build.SUPPORTED_ABIS.joinToString(","),
            "s_ext" to sExt,
            "r_ext" to rExt,
            "s_ext_api" to "Build.VERSION_CODES.S",
            "r_ext_api" to "Build.VERSION_CODES.R",
            "results_path" to DeviceRunReporter.resultsPath(),
        )
    }
}

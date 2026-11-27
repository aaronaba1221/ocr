// :ocr/src/testFree -- runs only in the `free` variants (freeDebugUnitTest / freeReleaseUnitTest).
package app.ebook.ocr

import app.ebook.ocr.flavor.FlavorOcr
import app.ebook.ocr.tesseract.AssetOpener
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.zip.ZipFile

class FreeFlavorTest {
    @TempDir lateinit var dir: File
    private val noAssets = AssetOpener { throw java.io.FileNotFoundException(it) }

    @Test
    fun flavorIsFreeAndInstallsTesseractOnly() {
        assertEquals(DistributionFlavor.FREE, FlavorOcr.flavor)
        assertEquals(OcrEnginePolicy.FREE, FlavorOcr.policy)
        val engines = FlavorOcr.engines(dir, noAssets)
        assertEquals(listOf("tesseract4android"), engines.map { it.id })
        assertTrue(FlavorEngineGuard.violations(DistributionFlavor.FREE, engines).isEmpty())
        engines.forEach { it.close() }
    }

    @Test
    fun routerRoutesSingleAndMultiColumnPagesToTesseract() = runBlocking {
        val calls = mutableListOf<String>()
        val t = OcrFlavorPolicyTest().fake("tesseract4android", calls)
        val router = FlavorOcr.router(listOf(t))
        val req = OcrRequest(languageHints = listOf(OcrLanguage("en")))
        assertEquals(RouteReason.TESSERACT_FULL_PATH, router.recognize(OcrImage.FileImage(File(".")), req, PageColumnClass.SINGLE).decision.reason)
        assertEquals(RouteReason.MULTI_COLUMN_ALWAYS_TESSERACT, router.recognize(OcrImage.FileImage(File(".")), req, PageColumnClass.MULTI).decision.reason)
        assertEquals(listOf("tesseract4android", "tesseract4android"), calls)
    }

    @Test
    fun freeRouterRefusesAnMlKitEngine() {
        val c = mutableListOf<String>()
        val f = OcrFlavorPolicyTest()
        assertThrows(IllegalStateException::class.java) {
            FlavorOcr.router(listOf(f.fake("tesseract4android", c), f.fake("mlkit-v2", c, spdx = "LicenseRef-Google-MLKit-APIs-Terms")))
        }
    }

    /**
     * The free test runtime classpath (Gradle: freeDebugUnitTestRuntimeClasspath, which mirrors the free runtime graph plus
     * test libraries) must not contain ML Kit, Play services or Firebase classes. On the box this runs against the
     * hand-built free classpath (scripts/run-jvm-tests.sh); under Gradle it checks the real resolved graph.
     */
    @Test
    fun freeClasspathHasNoGoogleSdks() {
        for (cls in listOf("com.google.mlkit.vision.text.TextRecognition", "com.google.android.gms.tasks.Task", "com.google.firebase.FirebaseApp", "app.ebook.ocr.mlkit.MlKitOcrEngine")) {
            assertThrows(ClassNotFoundException::class.java, { Class.forName(cls) }, "$cls must not be loadable in free")
        }
        val forbidden = listOf("com/google/mlkit/", "com/google/android/gms/", "com/google/firebase/", "com/google/android/play/")
        val entries = System.getProperty("java.class.path").split(File.pathSeparator).map(::File)
        val offenders = entries.filter { it.isFile && it.name.endsWith(".jar") }.filter { jar ->
            ZipFile(jar).use { z -> z.entries().asSequence().any { e -> forbidden.any { e.name.startsWith(it) } } }
        } + entries.filter { it.isDirectory }.filter { d -> forbidden.any { File(d, it).exists() } }
        assertFalse(offenders.isNotEmpty(), "Google SDK classes on the free classpath: $offenders")
    }
}

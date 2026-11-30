package app.ebook.ocr

import app.ebook.ocr.tesseract.TessBackend
import app.ebook.ocr.tesseract.TessPage
import app.ebook.ocr.tesseract.TessSession
import app.ebook.ocr.tesseract.TessWord
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** Fake of the native Tesseract layer for JVM tests. Records calls, threads and concurrency per session. */
class FakeTessBackend(
    var words: List<TessWord> = emptyList(),
    var pageW: Int = 1000,
    var pageH: Int = 1400,
    var scale: Float = 1f,
    var initOk: Boolean = true,
    var failWith: Throwable? = null,
    /** When set, recognizeWords() blocks until stop() is called (or 5 s pass). */
    var blockUntilStopped: Boolean = false,
    /**
     * When false with [blockUntilStopped], stop() records the call but does not unblock recognizeWords()
     * (layout analysis in real Tesseract has no cancel check). The test must call [FakeSession.releaseRecognize].
     */
    var stopUnblocksRecognize: Boolean = true,
    var hocrText: String = "<div class='ocr_page'/>",
) : TessBackend {
    val sessions = mutableListOf<FakeSession>()
    val pagesPrepared = AtomicInteger()
    val pagesReleased = AtomicInteger()
    val recognizing = CountDownLatch(1)

    /** Waits until every session created so far has been recycled. Test hook; not part of TessBackend. */
    fun awaitAllRecycled(timeoutMs: Long = 5_000): Boolean {
        val deadline = System.nanoTime() + timeoutMs * 1_000_000L
        val snapshot = synchronized(sessions) { sessions.toList() }
        for (s in snapshot) {
            val left = ((deadline - System.nanoTime()) / 1_000_000L).coerceAtLeast(0L)
            if (!s.awaitRecycled(left)) return false
        }
        return true
    }

    override fun newSession(): TessSession = FakeSession(this).also { synchronized(sessions) { sessions += it } }

    override fun preparePage(image: OcrImage, rotationDegrees: Int, maxLongSidePx: Int): TessPage {
        pagesPrepared.incrementAndGet()
        val b = this
        return object : TessPage {
            override val uprightWidth = b.pageW
            override val uprightHeight = b.pageH
            override val scale = b.scale
            private var released = false
            override fun release() { if (!released) { released = true; b.pagesReleased.incrementAndGet() } }
        }
    }

    class FakeSession(private val b: FakeTessBackend) : TessSession {
        val calls = mutableListOf<String>()
        val threads = mutableSetOf<String>()
        val inside = AtomicInteger()
        var maxConcurrent = 0
        var psm = -1
        var initArgs: Triple<String, String, Int>? = null
        val stopped = CountDownLatch(1)
        private val stopRequested = AtomicBoolean(false)
        val released = CountDownLatch(1)
        val recycledLatch = CountDownLatch(1)
        val recycleThreads = mutableListOf<String>()
        @Volatile var recycled = false
        var clears = 0

        /** Waits until [recycle] has run. Test hook; not part of TessSession. */
        fun awaitRecycled(timeoutMs: Long = 5_000): Boolean =
            recycledLatch.await(timeoutMs, TimeUnit.MILLISECONDS)

        /** Unblocks a recognize that is ignoring stop() (test hook). */
        fun releaseRecognize() { released.countDown() }

        private fun enter(name: String) {
            synchronized(this) {
                calls += name
                threads += Thread.currentThread().name
                val n = inside.incrementAndGet()
                if (n > maxConcurrent) maxConcurrent = n
            }
            check(!recycled) { "use after recycle: $name" }
        }
        private fun exit() { inside.decrementAndGet() }

        override fun init(dataPath: String, language: String, oem: Int): Boolean { enter("init"); try { initArgs = Triple(dataPath, language, oem); return b.initOk } finally { exit() } }
        override fun setPageSegMode(psm: Int) { enter("psm"); this.psm = psm; exit() }
        override fun setVariable(name: String, value: String): Boolean { enter("var"); exit(); return true }
        override fun setImage(page: TessPage) { enter("setImage"); exit() }
        override fun recognizeWords(): List<TessWord> {
            enter("recognize")
            try {
                b.failWith?.let { throw it }
                if (b.blockUntilStopped) {
                    b.recognizing.countDown()
                    if (b.stopUnblocksRecognize) {
                        stopped.await(5, TimeUnit.SECONDS)
                    } else {
                        released.await(30, TimeUnit.SECONDS)
                    }
                    return emptyList()
                }
                Thread.sleep(5)
                return b.words
            } finally { exit() }
        }
        override fun hocr(): String? { enter("hocr"); exit(); return b.hocrText }
        override fun version(): String? = "5.5.1-fake"
        override fun stop() {
            synchronized(this) {
                if (recycled || !stopRequested.compareAndSet(false, true)) return
                calls += "stop"
            }
            stopped.countDown()
        }
        override fun clear() { enter("clear"); clears++; exit() }
        override fun recycle() {
            synchronized(this) {
                if (recycled) return
                calls += "recycle"
                val name = Thread.currentThread().name
                threads += name
                recycleThreads += name
                recycled = true
            }
            recycledLatch.countDown()
        }
    }
}

object TessFixtures {
    /** Two side-by-side columns (blocks 0 and 1), [n] lines each, 3 words per line, prepared-image pixels. */
    fun twoColumns(n: Int = 6, conf: Float = 91f): List<TessWord> {
        val out = mutableListOf<TessWord>()
        var line = 0
        for (block in 0..1) {
            val x0 = if (block == 0) 100 else 560
            val blockBox = OcrRect(x0, 200, x0 + 340, 200 + n * 40)
            repeat(n) { i ->
                val y = 200 + i * 40
                val lineBox = OcrRect(x0, y, x0 + 340, y + 30)
                repeat(3) { k ->
                    out += app.ebook.ocr.tesseract.TessWord("${if (block == 0) "L" else "R"}$i-$k", conf, OcrRect(x0 + k * 110, y, x0 + k * 110 + 100, y + 30), block, blockBox, line, lineBox, conf)
                }
                line++
            }
        }
        return out
    }
}

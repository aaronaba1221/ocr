package app.ebook.ocr

import app.ebook.ocr.tesseract.Tess4AndroidBackend
import app.ebook.ocr.tesseract.TessBackend
import app.ebook.ocr.tesseract.TessSession
import app.ebook.ocr.tesseract.TessWord
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/** Wraps the real native backend and records session lifecycle, stop(), and recycle thread names. */
class InstrumentedTessSpy(private val real: TessBackend = Tess4AndroidBackend()) : TessBackend {
    val created = AtomicInteger()
    val recycled = AtomicInteger()
    val activeRecognitions = AtomicInteger()
    val peakRecognitions = AtomicInteger()
    val stopCalls = AtomicInteger()
    @Volatile var firstRecognitionStartNanos = 0L
    val lastStopNanos = AtomicLong()
    val lastRecycleNanos = AtomicLong()
    val lastRecognizeEndNanos = AtomicLong()
    val recycleThreads = CopyOnWriteArrayList<String>()

    override fun newSession(): TessSession {
        created.incrementAndGet()
        return Spy(real.newSession())
    }

    override fun preparePage(image: OcrImage, rotationDegrees: Int, maxLongSidePx: Int) =
        real.preparePage(image, rotationDegrees, maxLongSidePx)

    private inner class Spy(private val d: TessSession) : TessSession by d {
        private val stopRequested = AtomicBoolean(false)

        override fun recognizeWords(): List<TessWord> {
            val now = activeRecognitions.incrementAndGet()
            peakRecognitions.accumulateAndGet(now) { a, b -> maxOf(a, b) }
            if (firstRecognitionStartNanos == 0L) firstRecognitionStartNanos = System.nanoTime()
            try {
                return d.recognizeWords()
            } finally {
                lastRecognizeEndNanos.set(System.nanoTime())
                activeRecognitions.decrementAndGet()
            }
        }

        override fun stop() {
            if (!stopRequested.compareAndSet(false, true)) return
            stopCalls.incrementAndGet()
            lastStopNanos.set(System.nanoTime())
            d.stop()
        }

        override fun recycle() {
            recycleThreads.add(Thread.currentThread().name)
            d.recycle()
            lastRecycleNanos.set(System.nanoTime())
            recycled.incrementAndGet()
        }
    }
}

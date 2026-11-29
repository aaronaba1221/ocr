// Shared machine-readable logger for the S22 device run.
// Every line goes to logcat tag OcrDeviceRun as KEY=VALUE pairs, and is appended to a JSON
// results file under the target app's external files dir (falls back to filesDir).
package app.ebook.ocr

import android.app.ActivityManager
import android.content.Context
import android.os.Debug
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

object DeviceRunReporter {
    const val TAG = "OcrDeviceRun"
    const val RESULTS_NAME = "ocr-device-run.json"
    const val NDJSON_NAME = "ocr-device-run.ndjson"

    private val events = CopyOnWriteArrayList<JSONObject>()
    private val pathLogged = AtomicBoolean(false)

    val targetContext: Context get() = DeviceTestAssets.targetContext

    /** App-specific external files dir, or internal filesDir if storage is unavailable. */
    fun resultsDir(): File {
        val ext = runCatching { targetContext.getExternalFilesDir(null) }.getOrNull()
        val dir = if (ext != null && (ext.isDirectory || ext.mkdirs())) ext else targetContext.filesDir
        dir.mkdirs()
        return dir
    }

    fun resultsFile(): File = File(resultsDir(), RESULTS_NAME)
    fun ndjsonFile(): File = File(resultsDir(), NDJSON_NAME)

    fun resultsPath(): String = resultsFile().absolutePath

    fun nativeHeapBytes(): Long = Debug.getNativeHeapAllocatedSize()

    /** Process PSS in kB. */
    fun pssKb(): Int {
        val mi = Debug.MemoryInfo()
        Debug.getMemoryInfo(mi)
        return mi.totalPss
    }

    /** ActivityManager PSS in kB if available, else Debug.MemoryInfo. */
    fun pssKbFromAm(): Int {
        val am = targetContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val pid = android.os.Process.myPid()
        val info = am?.getProcessMemoryInfo(intArrayOf(pid))?.firstOrNull()
        return info?.totalPss ?: pssKb()
    }

    fun kv(pairs: Array<out Pair<String, Any?>>): String =
        pairs.joinToString(" ") { (k, v) -> "$k=${fmt(v)}" }

    @Synchronized
    fun log(event: String, vararg pairs: Pair<String, Any?>) {
        maybeLogPath()
        val line = buildString {
            append("event=").append(event)
            if (pairs.isNotEmpty()) {
                append(' ')
                append(kv(pairs))
            }
        }
        Log.i(TAG, line)
        val obj = JSONObject()
        obj.put("event", event)
        obj.put("ts_ms", System.currentTimeMillis())
        for ((k, v) in pairs) obj.put(k, jsonValue(v))
        events.add(obj)
        runCatching { ndjsonFile().appendText(obj.toString() + "\n") }
        flushJson()
        // Keep the older audit file too (same directory when possible, plus filesDir).
        runCatching { File(targetContext.filesDir, "ocr-results.log").appendText(line + "\n") }
        runCatching { File(resultsDir(), "ocr-results.log").appendText(line + "\n") }
    }

    /** Start a sampler that tracks peak native heap and PSS while [block] runs. */
    inline fun <T> withMemoryTiming(intervalMs: Long = 50L, block: () -> T): TimedMem<T> {
        val beforeHeap = nativeHeapBytes()
        val beforePss = pssKb()
        val peakHeap = java.util.concurrent.atomic.AtomicLong(beforeHeap)
        val peakPss = java.util.concurrent.atomic.AtomicInteger(beforePss)
        val running = java.util.concurrent.atomic.AtomicBoolean(true)
        val sampler = Thread({
            while (running.get()) {
                peakHeap.accumulateAndGet(nativeHeapBytes()) { a, b -> maxOf(a, b) }
                peakPss.accumulateAndGet(pssKb()) { a, b -> maxOf(a, b) }
                try { Thread.sleep(intervalMs) } catch (_: InterruptedException) { break }
            }
        }, "ocr-mem-sampler").apply { isDaemon = true; start() }
        val t0 = System.nanoTime()
        val result = try {
            block()
        } finally {
            running.set(false)
            sampler.interrupt()
            runCatching { sampler.join(1_000) }
        }
        val wallMs = (System.nanoTime() - t0) / 1_000_000L
        val afterHeap = nativeHeapBytes()
        val afterPss = pssKb()
        peakHeap.accumulateAndGet(afterHeap) { a, b -> maxOf(a, b) }
        peakPss.accumulateAndGet(afterPss) { a, b -> maxOf(a, b) }
        return TimedMem(
            result = result,
            wallMs = wallMs,
            heapBeforeKb = beforeHeap / 1024,
            heapPeakKb = peakHeap.get() / 1024,
            heapAfterKb = afterHeap / 1024,
            pssBeforeKb = beforePss,
            pssPeakKb = peakPss.get(),
            pssAfterKb = afterPss,
        )
    }

    private fun maybeLogPath() {
        if (pathLogged.compareAndSet(false, true)) {
            val path = resultsPath()
            Log.i(TAG, "event=RESULTS_PATH path=$path")
        }
    }

    @Synchronized
    private fun flushJson() {
        val root = JSONObject()
        root.put("tag", TAG)
        root.put("results_path", resultsPath())
        root.put("event_count", events.size)
        val arr = JSONArray()
        events.forEach { arr.put(it) }
        root.put("events", arr)
        resultsFile().writeText(root.toString(2))
    }

    private fun fmt(v: Any?): String = when (v) {
        null -> "null"
        is Double, is Float -> "%s".format(v)
        is Array<*> -> v.joinToString(",")
        is Iterable<*> -> v.joinToString(",")
        else -> v.toString().replace(' ', '_')
    }

    private fun jsonValue(v: Any?): Any = when (v) {
        null -> JSONObject.NULL
        is Number, is Boolean, is String -> v
        is Array<*> -> JSONArray(v.map { jsonValue(it) })
        is Iterable<*> -> JSONArray(v.map { jsonValue(it) })
        else -> v.toString()
    }

    data class TimedMem<T>(
        val result: T,
        val wallMs: Long,
        val heapBeforeKb: Long,
        val heapPeakKb: Long,
        val heapAfterKb: Long,
        val pssBeforeKb: Int,
        val pssPeakKb: Int,
        val pssAfterKb: Int,
    ) {
        fun pairs(prefix: String = ""): Array<Pair<String, Any?>> = arrayOf(
            "${prefix}wall_ms" to wallMs,
            "${prefix}heap_before_kb" to heapBeforeKb,
            "${prefix}heap_peak_kb" to heapPeakKb,
            "${prefix}heap_after_kb" to heapAfterKb,
            "${prefix}pss_before_kb" to pssBeforeKb,
            "${prefix}pss_peak_kb" to pssPeakKb,
            "${prefix}pss_after_kb" to pssAfterKb,
        )
    }
}

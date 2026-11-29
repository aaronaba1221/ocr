package app.ebook.ocr

import app.ebook.ocr.eval.DeviceRunEventLog
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class DeviceRunEventLogTest {
    @TempDir
    lateinit var dir: File

    @Test
    fun aggregateContainsEveryEventAcrossSimulatedProcessRestarts() {
        val ndjson = File(dir, "ocr-device-run.ndjson")
        val json = File(dir, "ocr-device-run.json")

        // Process 1 writes DEVICE_ENV, then dies (in-memory list is gone).
        DeviceRunEventLog.appendAndRewrite(
            ndjson, json,
            jsonLine = """{"event":"DEVICE_ENV","fingerprint":"samsung/r0qsqw/r0q","s_ext":23}""",
            tag = "OcrDeviceRun",
            extra = mapOf("results_path" to json.absolutePath),
        )
        // Process 2 would previously overwrite the JSON with only its own last event.
        DeviceRunEventLog.appendAndRewrite(
            ndjson, json,
            jsonLine = """{"event":"CER","page":"p01","cer_len":0.0045}""",
            tag = "OcrDeviceRun",
            extra = mapOf("results_path" to json.absolutePath),
        )
        DeviceRunEventLog.appendAndRewrite(
            ndjson, json,
            jsonLine = """{"event":"MAX_INSTANCES","max":2}""",
            tag = "OcrDeviceRun",
            extra = mapOf("results_path" to json.absolutePath),
        )

        val lines = ndjson.readLines().filter { it.isNotBlank() }
        assertEquals(3, lines.size)
        assertTrue(lines[0].contains("\"DEVICE_ENV\""))
        assertTrue(lines[1].contains("\"CER\""))
        assertTrue(lines[2].contains("\"MAX_INSTANCES\""))

        val body = json.readText()
        assertFalse(json.resolveSibling(json.name + ".tmp").exists(), "tmp file must be replaced away")
        assertTrue(body.contains("\"event_count\": 3"), body)
        assertTrue(body.contains("\"DEVICE_ENV\""), body)
        assertTrue(body.contains("\"CER\""), body)
        assertTrue(body.contains("\"MAX_INSTANCES\""), body)
        assertTrue(body.contains("\"tag\": \"OcrDeviceRun\""), body)
        assertTrue(body.contains("\"results_path\": "), body)
        // The last event must not be the only one in the array.
        val eventsBlock = body.substringAfter("\"events\": [").substringBeforeLast("]")
        assertEquals(3, eventsBlock.count { it == '{' }, eventsBlock)
    }

    @Test
    fun rewriteAggregateFromExistingNdjsonWithoutAppending() {
        val ndjson = File(dir, "ocr-device-run.ndjson")
        val json = File(dir, "ocr-device-run.json")
        ndjson.writeText(
            """
            {"event":"A","n":1}
            {"event":"B","n":2}

            """.trimIndent() + "\n",
        )
        DeviceRunEventLog.rewriteAggregate(ndjson, json, tag = "OcrDeviceRun")
        val body = json.readText()
        assertTrue(body.contains("\"event_count\": 2"), body)
        assertTrue(body.contains("\"A\""))
        assertTrue(body.contains("\"B\""))
    }

    @Test
    fun aggregateEscapesControlCharactersInExtraFields() {
        val ndjson = File(dir, "ocr-device-run.ndjson")
        val json = File(dir, "ocr-device-run.json")
        DeviceRunEventLog.rewriteAggregate(
            ndjson,
            json,
            tag = "OcrDeviceRun",
            extra = mapOf("note" to "a\\b\"c\n\t"),
        )
        val body = json.readText()
        assertTrue(body.contains("\"note\": \"a\\\\b\\\"c\\n\\t\""), body)
    }
}

// Append-only ndjson + atomic aggregate JSON writer for device-run logs.
// Each `am instrument` is a new process, so an in-memory event list cannot be the source of
// the aggregate file — rebuild it from the ndjson after every append.
package app.ebook.ocr.eval

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

object DeviceRunEventLog {
    /**
     * Append one already-serialized JSON object as a single ndjson line (creates [ndjson]'s
     * parent directory if needed) and rewrite [aggregate] atomically from the full ndjson.
     */
    fun appendAndRewrite(
        ndjson: File,
        aggregate: File,
        jsonLine: String,
        tag: String,
        extra: Map<String, String> = emptyMap(),
    ) {
        append(ndjson, jsonLine)
        rewriteAggregate(ndjson, aggregate, tag, extra)
    }

    fun append(ndjson: File, jsonLine: String) {
        ndjson.parentFile?.mkdirs()
        ndjson.appendText(jsonLine.trimEnd() + "\n")
    }

    /**
     * Rebuild [aggregate] from every non-blank line of [ndjson]. Writes to a sibling
     * `.tmp` file and then replaces [aggregate] with an atomic move when the filesystem
     * supports it, so a crash mid-write cannot leave a truncated JSON.
     */
    fun rewriteAggregate(
        ndjson: File,
        aggregate: File,
        tag: String,
        extra: Map<String, String> = emptyMap(),
    ) {
        val lines = if (ndjson.isFile) {
            ndjson.readLines().map { it.trim() }.filter { it.isNotEmpty() }
        } else {
            emptyList()
        }
        aggregate.parentFile?.mkdirs()
        val body = buildString {
            append("{\n")
            append("  \"tag\": ").append(jsonString(tag)).append(",\n")
            for ((k, v) in extra) {
                append("  ").append(jsonString(k)).append(": ").append(jsonString(v)).append(",\n")
            }
            append("  \"event_count\": ").append(lines.size).append(",\n")
            append("  \"events\": [\n")
            lines.forEachIndexed { i, line ->
                append("    ").append(line)
                if (i < lines.lastIndex) append(',')
                append('\n')
            }
            append("  ]\n")
            append("}\n")
        }
        val tmp = File(aggregate.parentFile, aggregate.name + ".tmp")
        tmp.writeText(body)
        try {
            Files.move(
                tmp.toPath(),
                aggregate.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING,
            )
        } catch (_: Exception) {
            if (aggregate.exists() && !aggregate.delete()) {
                // Fall through and try rename / direct write anyway.
            }
            if (!tmp.renameTo(aggregate)) {
                aggregate.writeText(body)
                tmp.delete()
            }
        }
    }

    private fun jsonString(s: String): String = buildString {
        append('"')
        for (c in s) when (c) {
            '\\' -> append("\\\\")
            '"' -> append("\\\"")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            else -> if (c.code < 0x20) append("\\u%04x".format(c.code)) else append(c)
        }
        append('"')
    }
}

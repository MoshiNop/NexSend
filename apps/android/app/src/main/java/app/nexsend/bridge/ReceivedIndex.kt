package app.nexsend.bridge

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * The list of received files on the Files page, oldest first, kept in [file].
 *
 * It only names files that were saved elsewhere: dropping an entry never touches the file itself.
 * Only the newest [limit] entries are kept.
 */
class ReceivedIndex(private val file: File, private val limit: Int = MAX_ENTRIES) {

    data class Entry(
        val relPath: String,
        val name: String,
        val sizeBytes: Long,
        /** Where the file was saved: a `content://` address or a path. */
        val target: String,
        val timestampMs: Long,
    )

    @Synchronized
    fun entries(): List<Entry> {
        if (!file.exists()) return emptyList()
        val arr = safeCatching("ReceivedIndex", "read received index") { JSONArray(file.readText()) }
            ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            arr.optJSONObject(i)?.let { obj ->
                Entry(
                    relPath = obj.optString("relPath"),
                    name = obj.optString("name").ifBlank { "File" },
                    sizeBytes = obj.optLong("sizeBytes", 0L),
                    target = obj.optString("exportedUriOrPath"),
                    timestampMs = obj.optLong("timestampMs", 0L),
                )
            }
        }.takeLast(limit)
    }

    /** Adds [entry] as the newest one, in place of an older entry for the same saved file. */
    @Synchronized
    fun record(entry: Entry) {
        write(entries().filter { it.target != entry.target } + entry)
    }

    @Synchronized
    fun removeTargets(targets: Set<String>) {
        val before = entries()
        val kept = before.filter { it.target !in targets }
        if (kept.size != before.size) write(kept)
    }

    @Synchronized
    fun clear() = write(emptyList())

    private fun write(entries: List<Entry>) {
        val arr = JSONArray()
        for (entry in entries.takeLast(limit)) {
            arr.put(
                JSONObject().apply {
                    put("relPath", entry.relPath)
                    put("name", entry.name)
                    put("sizeBytes", entry.sizeBytes.coerceAtLeast(0L))
                    put("exportedUriOrPath", entry.target)
                    put("timestampMs", entry.timestampMs)
                }
            )
        }
        val tmp = File(file.parentFile, "${file.name}.tmp")
        tmp.writeText(arr.toString())
        if (!tmp.renameTo(file)) {
            file.writeText(arr.toString())
            tmp.delete()
        }
    }

    companion object {
        const val MAX_ENTRIES = 200
    }
}

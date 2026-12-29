package com.rfwatch.core.cs.spy

import java.io.File
import java.io.IOException

/** Identifies one installed copy of an app. [bytes]: size of all its APKs, for system apps replaced without a new version. */
data class AppCopy(val packageName: String, val versionCode: Long, val updatedMs: Long, val bytes: Long)

/**
 * Remembers which trackers each app holds, because unpacking every app takes a while. One small text file: only package names,
 * version numbers and tracker ids. Dropped as a whole when the tracker lists change. Safe to use from several threads.
 */
class TrackerCache(private val file: File, private val lists: () -> TrackerDb) {
    constructor(file: File, db: TrackerDb) : this(file, { db })

    private class Entry(val copy: AppCopy, val ids: List<String>)

    // Not worked out for a wipe, which must work even if the lists are broken.
    private val header by lazy { "rfwatch-trackers-1 ${lists().version}" }
    private var entries: LinkedHashMap<String, Entry>? = null
    private var unsaved = false
    private var wipes = 0

    /** Pass to [put], so that a scan still running when the person wipes doesn't write its results back. */
    val ticket: Int @Synchronized get() = wipes

    /** Null: not known, or known only for another version of the app. */
    @Synchronized fun get(copy: AppCopy): List<TrackerHit>? {
        val e = loaded()[copy.packageName]?.takeIf { it.copy == copy } ?: return null
        val db = lists()
        return e.ids.map { db.byId(it) ?: return null }
    }

    @Synchronized fun put(copy: AppCopy, hits: List<TrackerHit>, ticket: Int) {
        if (ticket != wipes) return
        loaded()[copy.packageName] = Entry(copy, hits.map { it.id })
        unsaved = true
    }

    /** Forgets apps that are no longer installed. */
    @Synchronized fun keepOnly(installed: (String) -> Boolean) {
        if (loaded().keys.retainAll { installed(it) }) unsaved = true
    }

    /** Writes a new file and swaps it in, so a crash can't leave half of one. A full disk only costs the next scan some time. */
    @Synchronized fun save() {
        if (!unsaved) return
        val text = buildString {
            append(header).append('\n')
            for (e in loaded().values) e.copy.run { append("$packageName\t$versionCode\t$updatedMs\t$bytes\t${e.ids.joinToString(",")}\n") }
        }
        val temp = File(file.path + ".new")
        try {
            temp.writeText(text)
            if (temp.renameTo(file)) unsaved = false else temp.delete()
        } catch (_: IOException) { temp.delete() }
    }

    @Synchronized fun wipe() {
        wipes++
        entries = LinkedHashMap()
        unsaved = false
        file.delete()
        File(file.path + ".new").delete()
    }

    private fun loaded(): LinkedHashMap<String, Entry> = entries ?: LinkedHashMap<String, Entry>().also { map ->
        try {
            val lines = if (file.isFile) file.readLines() else emptyList()
            if (lines.firstOrNull() == header) for (line in lines.drop(1)) {
                val c = line.split('\t')
                if (c.size != 5) continue
                val copy = AppCopy(c[0], c[1].toLongOrNull() ?: continue, c[2].toLongOrNull() ?: continue, c[3].toLongOrNull() ?: continue)
                map[c[0]] = Entry(copy, c[4].split(',').filter { it.isNotEmpty() })
            }
        } catch (_: IOException) { map.clear() }
        entries = map
    }
}

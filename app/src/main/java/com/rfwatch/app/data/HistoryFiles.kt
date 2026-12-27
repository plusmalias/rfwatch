package com.rfwatch.app.data

import java.io.File

/** File moves for a history database that cannot be opened: it is set aside, never deleted. */
internal object HistoryFiles {
    private const val MARK = ".unreadable-"
    private val SIDECARS = listOf("-wal", "-shm", "-journal")

    /**
     * Renames [db] and its SQLite side files to `<name>.unreadable-<stamp>…` so a fresh database can
     * take its place. All or nothing: on failure everything is moved back and false is returned.
     */
    fun setAside(db: File, stamp: Long): Boolean {
        var n = stamp
        while (File(db.path + MARK + n).exists()) n++
        val target = db.path + MARK + n
        val moved = ArrayList<Pair<File, File>>()
        // Side files first: a leftover -wal must never sit beside the new database.
        for (suffix in SIDECARS + "") {
            val from = File(db.path + suffix)
            if (!from.exists()) continue
            val to = File(target + suffix)
            if (!from.renameTo(to)) {
                moved.asReversed().forEach { (original, now) -> now.renameTo(original) }
                return false
            }
            moved += from to to
        }
        return true
    }

    /**
     * For "wipe all data": deletes every set-aside copy and, unless it is the open database (whose
     * tables are cleared through Room), [db] itself with its side files.
     */
    fun deleteUnopened(db: File, mainIsOpen: Boolean) {
        db.parentFile?.listFiles { f -> f.name.startsWith(db.name + MARK) }.orEmpty().forEach { it.delete() }
        if (!mainIsOpen) (SIDECARS + "").forEach { File(db.path + it).delete() }
    }
}

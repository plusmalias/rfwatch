package com.rfwatch.app.data

import java.io.File

/** File moves for a history database that cannot be opened: it is set aside, never deleted. */
internal object HistoryFiles {
    private const val MARK = ".unreadable-"
    private val SIDECARS = listOf("-wal", "-shm", "-journal")

    /** A stamp from [from] on that no earlier set-aside file uses. */
    fun freeStamp(db: File, from: Long): Long {
        var n = from
        while ((SIDECARS + "").any { File(db.path + MARK + n + it).exists() }) n++
        return n
    }

    /** Whether the move to [stamp] was completed: the main file goes last. */
    fun wasSetAside(db: File, stamp: Long): Boolean = File(db.path + MARK + stamp).exists()

    /**
     * Undoes a [setAside] cut short by a crash, which leaves [db] in place without the side files
     * holding its newest rows. Call before opening [db]. False if a side file could not be put back;
     * [db] must then not be opened, or it would go on without them.
     */
    fun undoHalfMove(db: File): Boolean {
        if (!db.exists()) return true
        val names = db.parentFile?.list().orEmpty()
        return SIDECARS.all { suffix ->
            names.filter { it.startsWith(db.name + MARK) && it.endsWith(suffix) }
                .filter { !File(db.parentFile, it.removeSuffix(suffix)).exists() }
                .all { orphan ->
                    val home = File(db.path + suffix)
                    !home.exists() && File(db.parentFile, orphan).renameTo(home)
                }
        }
    }

    /**
     * Renames [db] and its SQLite side files to `<name>.unreadable-<stamp>…` so a fresh database can
     * take its place; [stamp] comes from [freeStamp]. All or nothing: on failure everything is moved
     * back and false is returned.
     */
    fun setAside(db: File, stamp: Long): Boolean {
        val target = db.path + MARK + stamp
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

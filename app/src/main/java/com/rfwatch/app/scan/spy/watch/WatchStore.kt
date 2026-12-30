package com.rfwatch.app.scan.spy.watch

import com.rfwatch.app.scan.spy.SealedFile
import com.rfwatch.core.cs.spy.Reading
import com.rfwatch.core.cs.spy.WatchFile
import com.rfwatch.core.cs.spy.WatchNote
import com.rfwatch.core.cs.spy.WhyNot

/**
 * What monitoring noticed, in one encrypted file on this phone only. With [remember] off, or while the file can't be opened,
 * it is kept in memory alone. Touches the disk and the Keystore, so call it off the main thread.
 */
internal class WatchStore(
    private val file: SealedFile,
    private val remember: () -> Boolean,
    private val unlocked: () -> Boolean,
    private val now: () -> Long,
) {
    private val lock = Any()
    /** Changed under [lock], but read without it: the main thread asks, and mustn't wait for the disk. */
    @Volatile private var wipes = 0
    private var kept = WatchFile()
    /** [kept] holds what is in the file, so writing it loses nothing. */
    private var opened = false
    private var lost = false
    private var unsaved = false
    private var whileOff = false

    /** Take one before starting work, and hand it back to [update]: work still running during a wipe must not write its result back. */
    val ticket: Int get() = wipes

    fun current(): WatchFile = synchronized(lock) { open(); kept }

    /** [then] runs before any wipe can come in between, or not at all. False: everything was wiped since [ticket]. */
    fun update(ticket: Int, save: Boolean = true, then: () -> Unit = {}, change: (WatchFile) -> WatchFile): Boolean = synchronized(lock) {
        if (ticket != wipes) return false
        open()
        val next = change(kept)
        if (next != kept) { kept = next; unsaved = true }
        if (save) save()
        then()
        true
    }

    fun notes(): Reading<List<WatchNote>> = synchronized(lock) {
        open()
        val notes = kept.recent(now()).map { it.toNote() }
        when {
            // What was noticed since the app started is worth showing, whatever became of the file.
            notes.isNotEmpty() -> Reading.Read(notes)
            !unlocked() -> Reading.NotRead(WhyNot.PHONE_LOCKED)
            !remember() -> Reading.NotRead(WhyNot.NEEDS_PERMISSION, SWITCHED_OFF)
            lost -> Reading.NotRead(WhyNot.FORMAT_NOT_RECOGNISED, WatchFile.UNREADABLE)
            !opened -> Reading.NotRead(WhyNot.FAILED, NOT_ANSWERING)
            else -> Reading.Read(notes)
        }
    }

    /** Deletes the file and destroys its key. False if something is left. */
    fun wipe(): Boolean = synchronized(lock) {
        wipes++
        kept = WatchFile()
        opened = false; lost = false; unsaved = false; whileOff = false
        file.delete()
    }

    private fun open() {
        if (!unlocked()) return
        if (!remember()) {
            whileOff = true
            opened = false
            return
        }
        if (whileOff) {
            // Noticed while nothing was to be remembered, so it isn't written down now either.
            whileOff = false
            kept = WatchFile(accessibility = kept.accessibility, notificationAccess = kept.notificationAccess)
        }
        if (opened) return
        when (val o = file.read()) {
            is SealedFile.Opened.Nothing -> opened = true
            is SealedFile.Opened.Lost -> { opened = true; lost = true }
            is SealedFile.Opened.Unavailable -> return
            is SealedFile.Opened.Text -> {
                opened = true
                when (val r = WatchFile.decode(o.text)) {
                    is Reading.Read -> kept = kept.over(r.value, now())
                    is Reading.NotRead -> lost = true
                }
            }
        }
    }

    private fun save() {
        if (!unsaved || !opened || !remember()) return
        // Not saved: it stays in memory, and the next change tries again.
        try {
            file.write(kept.encode())
            unsaved = false
        } catch (_: Exception) {
        }
    }

    internal companion object {
        const val SWITCHED_OFF = "Remembering scans is switched off, so earlier changes aren't kept."
        const val NOT_ANSWERING = "What RF Watch noticed earlier couldn't be opened this time."
    }
}

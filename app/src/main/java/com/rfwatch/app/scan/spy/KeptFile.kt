package com.rfwatch.app.scan.spy

import android.content.Context
import android.os.UserManager
import com.rfwatch.core.cs.spy.Reading
import com.rfwatch.core.cs.spy.WhyNot
import java.io.File

/**
 * One thing the spyware check remembers, in one encrypted file on this phone only. It works as WatchStore does: with
 * [remember] off, while the file can't be opened, or with the storage full, it goes on in memory alone, and [problem] says so.
 * Touches the disk and the Keystore, so call it off the main thread.
 */
internal class KeptFile<T : Any>(
    private val file: SealedFile,
    private val remember: () -> Boolean,
    private val unlocked: () -> Boolean,
    private val empty: () -> T,
    private val encode: (T) -> String,
    private val decode: (String) -> Reading<T>,
    /** What was gathered while the file couldn't be opened, joined with what turned out to be in it. */
    private val join: (inMemory: T, saved: T) -> T,
) {
    /** [name] is the file's and the key's own: wiping one must not take another's key. */
    constructor(context: Context, name: String, remember: () -> Boolean, empty: () -> T, encode: (T) -> String, decode: (String) -> Reading<T>, join: (T, T) -> T) : this(
        SealedFile({ File(context.noBackupFilesDir, name) }, KeystoreSeal("rfwatch_$name")), remember,
        { context.getSystemService(UserManager::class.java)?.isUserUnlocked != false }, empty, encode, decode, join,
    )

    private val lock = Any()
    /** Changed under [lock], but read without it: the main thread asks, and mustn't wait for the disk. */
    @Volatile private var wipes = 0
    private var kept: T? = null
    /** [kept] holds what is in the file, so writing it loses nothing. */
    private var opened = false
    private var lost = false
    private var unsaved = false
    private var failed = false
    private var whileOff = false

    /** Take one before starting work, and hand it back to [update]: work still running during a wipe must not write its result back. */
    val ticket: Int get() = wipes

    fun current(): T = synchronized(lock) { open(); now() }

    /** Null: everything was wiped since [ticket]. [save] gets the state before and after; what it leaves goes with the next save. */
    fun update(ticket: Int, save: (T, T) -> Boolean = { _, _ -> true }, change: (T) -> T): T? = synchronized(lock) {
        if (ticket != wipes) return null
        open()
        val before = now()
        val next = change(before)
        if (next != before) { kept = next; unsaved = true }
        if (save(before, next)) save()
        next
    }

    /** Why earlier things may be missing, or the latest ones may not outlast this run. Null: all is well. */
    fun problem(): Reading.NotRead? = synchronized(lock) {
        open()
        when {
            !unlocked() -> Reading.NotRead(WhyNot.PHONE_LOCKED)
            !remember() -> Reading.NotRead(WhyNot.NEEDS_PERMISSION, SWITCHED_OFF)
            !opened -> Reading.NotRead(WhyNot.FAILED, NOT_ANSWERING)
            failed -> Reading.NotRead(WhyNot.FAILED, NOT_SAVED)
            lost -> Reading.NotRead(WhyNot.FORMAT_NOT_RECOGNISED, LOST)
            else -> null
        }
    }

    /** Deletes the file and destroys its key. False if something is left. */
    fun wipe(): Boolean = synchronized(lock) {
        wipes++
        kept = null
        opened = false; lost = false; unsaved = false; failed = false; whileOff = false
        file.delete()
    }

    private fun now(): T = kept ?: empty().also { kept = it }

    private fun open() {
        if (!unlocked()) return
        if (!remember()) {
            whileOff = true
            opened = false
            return
        }
        // Gathered while nothing was to be remembered, so it isn't written down now either.
        if (whileOff) { whileOff = false; kept = null; unsaved = false }
        if (opened) return
        when (val o = file.read()) {
            is SealedFile.Opened.Nothing -> opened = true
            is SealedFile.Opened.Lost -> { opened = true; lost = true }
            is SealedFile.Opened.Unavailable -> return
            is SealedFile.Opened.Text -> {
                opened = true
                when (val r = decode(o.text)) {
                    is Reading.Read -> kept = kept?.let { join(it, r.value) } ?: r.value
                    is Reading.NotRead -> lost = true
                }
            }
        }
    }

    private fun save() {
        if (!unsaved || !opened || !remember()) return
        // Not saved: it stays in memory, and the next change tries again.
        try {
            file.write(encode(now()))
            unsaved = false
            failed = false
        } catch (_: Exception) {
            failed = true
        }
    }

    internal companion object {
        const val SWITCHED_OFF = "Remembering scans is switched off, so this isn't kept."
        const val NOT_ANSWERING = "What was kept earlier couldn't be opened this time."
        const val NOT_SAVED = "The latest couldn't be saved. Check that the phone has free storage."
        const val LOST = "What was kept earlier can't be opened any more."
    }
}

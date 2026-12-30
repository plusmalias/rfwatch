package com.rfwatch.app.ui.screens.spyware

import android.content.Context
import android.os.UserManager
import com.rfwatch.app.scan.spy.KeystoreSeal
import com.rfwatch.app.scan.spy.SealedFile
import com.rfwatch.core.cs.spy.Reading
import com.rfwatch.core.cs.spy.WhyNot
import java.io.File

/** When the person last looked at each thing no app can check. Both reads and writes can touch the disk. */
interface LooksPart {
    /** Take one before starting work, and hand it back: work still running during a wipe must not write its result back. */
    val ticket: Int
    fun looked(): Reading<Map<String, Long>>
    /** False when it couldn't be kept. */
    fun markLooked(id: String, ticket: Int): Boolean
    /** False if something is left. */
    fun wipe(): Boolean
}

/**
 * Those dates, in one encrypted file on this phone only. It names checks, never apps. With [remember] off, or while the file can't
 * be opened, they are kept in memory alone.
 */
internal class LookStore(
    private val file: SealedFile,
    private val remember: () -> Boolean,
    private val unlocked: () -> Boolean = { true },
    private val now: () -> Long = System::currentTimeMillis,
) : LooksPart {
    constructor(context: Context, remember: () -> Boolean) : this(
        SealedFile({ File(context.noBackupFilesDir, "spyware_looked") }, KeystoreSeal("rfwatch_spyware_looked")), remember,
        { context.getSystemService(UserManager::class.java)?.isUserUnlocked != false },
    )

    private val lock = Any()
    /** Changed under [lock], but read without it: the main thread asks, and mustn't wait for the disk. */
    @Volatile private var wipes = 0
    private var kept = emptyMap<String, Long>()
    private var opened = false
    private var lost = false

    override val ticket: Int get() = wipes

    override fun looked(): Reading<Map<String, Long>> = synchronized(lock) {
        open()
        when {
            kept.isNotEmpty() -> Reading.Read(kept)
            !unlocked() -> Reading.NotRead(WhyNot.PHONE_LOCKED)
            !remember() -> Reading.NotRead(WhyNot.NEEDS_PERMISSION)
            lost -> Reading.NotRead(WhyNot.FORMAT_NOT_RECOGNISED)
            !opened -> Reading.NotRead(WhyNot.FAILED)
            else -> Reading.Read(kept)
        }
    }

    override fun markLooked(id: String, ticket: Int): Boolean = synchronized(lock) {
        if (ticket != wipes) return false
        open()
        kept = kept + (id to now())
        if (!opened || !remember()) return false
        try { file.write(encode(kept)); lost = false; true } catch (_: Exception) { false }
    }

    override fun wipe(): Boolean = synchronized(lock) {
        wipes++
        kept = emptyMap(); opened = false; lost = false
        file.delete()
    }

    private fun open() {
        if (!unlocked()) return
        if (!remember()) { opened = false; return }
        if (opened) return
        when (val o = file.read()) {
            is SealedFile.Opened.Nothing -> opened = true
            is SealedFile.Opened.Lost -> { opened = true; lost = true }
            is SealedFile.Opened.Unavailable -> return
            is SealedFile.Opened.Text -> {
                opened = true
                // What was looked at since wins over what was in the file.
                decode(o.text)?.let { kept = it + kept } ?: run { lost = true }
            }
        }
    }

    internal companion object {
        private const val VERSION = "v1"
        fun encode(looked: Map<String, Long>) = (listOf(VERSION) + looked.map { "${it.value}\t${it.key}" }).joinToString("\n")
        /** Null: not a file this version can read. */
        fun decode(text: String): Map<String, Long>? {
            val lines = text.split("\n")
            if (lines.first() != VERSION) return null
            return lines.drop(1).associate { l -> l.substringAfter('\t') to (l.substringBefore('\t').toLongOrNull() ?: return null) }
        }
    }
}

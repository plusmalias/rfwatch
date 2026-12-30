package com.rfwatch.app.scan.spy

import android.content.Context
import com.rfwatch.app.ui.screens.spyware.DataDaysPart
import com.rfwatch.core.cs.spy.DataDay
import com.rfwatch.core.cs.spy.DataUseFile
import com.rfwatch.core.cs.spy.Reading

/** What each app sent and received per day, kept longer than Android's own records and also for apps removed since. */
class DataUseLog internal constructor(private val kept: KeptFile<DataUseFile>) : DataDaysPart {

    constructor(context: Context, remember: () -> Boolean) : this(
        KeptFile(context.applicationContext, "spyware_data_days", remember, ::DataUseFile, DataUseFile::encode, DataUseFile::decode, join = { inMemory, saved -> saved.with(inMemory.days) }),
    )

    /** Take one before reading, so that a wipe during the read isn't undone by its result. */
    internal val ticket: Int get() = kept.ticket

    internal fun add(ticket: Int, days: List<DataDay>) { kept.update(ticket) { it.with(days) } }

    /** Newest first. Off the main thread. */
    override fun days(pkg: String): Reading<List<DataDay>> {
        val found = kept.current().of(pkg)
        return if (found.isEmpty()) kept.problem() ?: Reading.Read(found) else Reading.Read(found)
    }

    /** Why the latest amounts may not outlast this run of the app. Null: they are saved. */
    fun notSaved(): Reading.NotRead? = kept.problem()

    /** For "delete everything" and for switching remembering off. False if something is left. */
    fun wipe(): Boolean = kept.wipe()
}

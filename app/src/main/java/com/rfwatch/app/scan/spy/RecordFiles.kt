package com.rfwatch.app.scan.spy

import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import com.rfwatch.app.BuildConfig
import com.rfwatch.core.cs.spy.RecordPhone
import com.rfwatch.core.cs.spy.RecordScope
import com.rfwatch.core.cs.spy.ScanReport
import com.rfwatch.core.cs.spy.SpywareRecord
import java.io.FileNotFoundException
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Makes the "Save a record" page and writes it where the person chose. Call off the main thread. */
internal object RecordFiles {
    const val MIME = "text/html"

    /** Says nothing about spyware or this app, since the name shows in file lists and in Downloads. */
    fun fileName(atMs: Long, zone: ZoneId = zone()): String =
        "phone-record-" + DateTimeFormatter.ofPattern("yyyy-MM-dd-HHmm", Locale.ROOT).format(Instant.ofEpochMilli(atMs).atZone(zone)) + ".html"

    fun html(report: ScanReport, scope: RecordScope, nowMs: Long = System.currentTimeMillis()): String =
        SpywareRecord.html(report, phone(), BuildConfig.VERSION_NAME, nowMs, zone(), scope)

    /** The maker's names only: the phone's own name in Settings often holds the owner's. */
    private fun phone(): RecordPhone {
        val maker = Build.MANUFACTURER.orEmpty().replaceFirstChar { it.titlecase(Locale.ROOT) }
        val model = Build.MODEL.orEmpty()
        return RecordPhone(
            model = if (model.startsWith(maker, ignoreCase = true)) model else "$maker $model".trim(),
            androidVersion = Build.VERSION.RELEASE.orEmpty(),
            securityPatch = Build.VERSION.SECURITY_PATCH,
            build = Build.DISPLAY,
        )
    }

    private fun zone(): ZoneId = runCatching { ZoneId.systemDefault() }.getOrDefault(ZoneOffset.UTC)

    /** Throws if the whole page couldn't be written; a half-written file is deleted, never left to pass for a record. */
    fun write(context: Context, to: Uri, html: String) {
        var started = false
        try {
            val out = try {
                context.contentResolver.openOutputStream(to, "wt")
            } catch (e: FileNotFoundException) { // some storage apps only know the other way of saying "replace"
                context.contentResolver.openOutputStream(to, "rwt")
            } ?: throw IOException("no stream")
            started = true
            out.use { it.write(html.toByteArray(Charsets.UTF_8)) }
        } catch (e: Exception) {
            if (started) delete(context, to) else deleteIfEmpty(context, to)
            throw e
        }
    }

    /** The picker makes the file before we write to it, so giving up would leave an empty one behind. Never deletes a file with content. */
    fun deleteIfEmpty(context: Context, uri: Uri) {
        val size = runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else null }
        }.getOrNull()
        if (size == 0L) delete(context, uri)
    }

    private fun delete(context: Context, uri: Uri) {
        runCatching { DocumentsContract.deleteDocument(context.contentResolver, uri) }
    }
}

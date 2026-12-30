package com.rfwatch.app.scan.spy

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import com.rfwatch.app.ui.screens.spyware.PairedPart
import com.rfwatch.core.cs.spy.PairedDevice
import com.rfwatch.core.cs.spy.PairedFile
import com.rfwatch.core.cs.spy.Reading
import com.rfwatch.core.cs.spy.SeenPaired
import com.rfwatch.core.cs.spy.WhyNot
import java.security.SecureRandom
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** What Android says about Bluetooth, so that the rest can be tested without a phone. */
internal interface PairedPhone {
    /** Null: the list can be read now. */
    fun problem(): WhyNot?
    /** Null: Android gave no answer, which is not the same as none. */
    fun bonded(): List<SeenPaired>?
}

/** The Bluetooth devices this phone is paired with, and which of them are new. Nothing is scanned or connected to. */
class PairedDevicesReader internal constructor(
    private val phone: PairedPhone,
    private val kept: KeptFile<PairedFile>,
    private val now: () -> Long = System::currentTimeMillis,
) : PairedPart {

    constructor(context: Context, remember: () -> Boolean) : this(
        AndroidPairedPhone(context.applicationContext),
        // Ids made with another salt can't be matched, so once the file opens, what it holds is used and nothing else.
        KeptFile(context.applicationContext, "spyware_paired", remember, ::newFile, PairedFile::encode, PairedFile::decode, join = { _, saved -> saved }),
    )

    override suspend fun read(): Reading<List<PairedDevice>> = withContext(Dispatchers.IO) {
        val ticket = kept.ticket
        val seen = when (val r = seen()) {
            is Reading.NotRead -> return@withContext r
            is Reading.Read -> r.value
        }
        val file = kept.update(ticket) { it.checked(seen, now()) } ?: return@withContext Reading.NotRead(WhyNot.FAILED, "Everything was wiped during the check.")
        Reading.Read(file.show(seen))
    }

    private fun seen(): Reading<List<SeenPaired>> = try {
        val list = phone.problem()?.let { return Reading.NotRead(it) } ?: phone.bonded()
        // Switched off meanwhile, Android gives an empty list that looks like "none".
        phone.problem()?.let { return Reading.NotRead(it) }
        if (list == null) Reading.NotRead(WhyNot.FAILED) else Reading.Read(list)
    } catch (_: SecurityException) {
        Reading.NotRead(WhyNot.NEEDS_PERMISSION)
    } catch (e: Exception) {
        Reading.NotRead(WhyNot.FAILED, e.javaClass.simpleName)
    } catch (e: LinkageError) {
        Reading.NotRead(WhyNot.FAILED, e.javaClass.simpleName)
    }

    /** Touches the disk. [compared] tells whether it could be saved. */
    override fun setMine(id: String, on: Boolean) { kept.update(kept.ticket) { it.marked(id, on) } }

    /** Since when new devices are told apart, or why they can't be. Off the main thread, after [read]. */
    override fun compared(): Reading<Long> = kept.problem() ?: kept.current().firstCheckMs?.let { Reading.Read(it) } ?: Reading.NotRead(WhyNot.FIRST_SCAN)

    /** For "delete everything" and for switching remembering off. A check still running then saves nothing. False if something is left. */
    fun wipe(): Boolean = kept.wipe()

    internal companion object {
        fun newFile() = PairedFile(ByteArray(32).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(java.util.Locale.ROOT, it) })
    }
}

private class AndroidPairedPhone(private val context: Context) : PairedPhone {
    private val adapter get() = context.getSystemService(BluetoothManager::class.java)?.adapter

    override fun problem(): WhyNot? {
        val a = adapter ?: return WhyNot.NOT_ON_THIS_PHONE
        if (Build.VERSION.SDK_INT >= 31 && context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) return WhyNot.NEEDS_PERMISSION
        return if (a.isEnabled) null else WhyNot.BLUETOOTH_OFF
    }

    @SuppressLint("MissingPermission") // checked in problem()
    override fun bonded(): List<SeenPaired>? = adapter?.bondedDevices?.map { SeenPaired(it.address, it.name, it.bluetoothClass?.deviceClass) }
}

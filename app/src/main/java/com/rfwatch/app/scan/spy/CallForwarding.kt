package com.rfwatch.app.scan.spy

import android.annotation.SuppressLint
import android.os.Build
import android.telephony.PhoneStateListener
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import androidx.annotation.RequiresApi
import java.util.concurrent.Executor
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

/**
 * Whether the phone shows "all calls are being sent on" for one SIM. Android reports the current value as soon as we
 * listen. Needs the phone permission. The number calls go to is never given to apps, and we don't ask for it.
 */
@SuppressLint("MissingPermission")
internal suspend fun callsAreForwarded(tm: TelephonyManager): Boolean {
    if (Build.VERSION.SDK_INT < 31) return withContext(Dispatchers.Main) { oldListener(tm) } // it needs a thread with a Looper
    var callback: ForwardingCallback? = null
    try {
        return suspendCancellableCoroutine { c ->
            callback = ForwardingCallback(c).also { tm.registerTelephonyCallback(DIRECT, it) }
        }
    } finally {
        callback?.let { tm.unregisterTelephonyCallback(it) }
    }
}

@Suppress("DEPRECATION")
@SuppressLint("MissingPermission")
private suspend fun oldListener(tm: TelephonyManager): Boolean {
    var listener: PhoneStateListener? = null
    try {
        return suspendCancellableCoroutine { c ->
            listener = object : PhoneStateListener() {
                override fun onCallForwardingIndicatorChanged(cfi: Boolean) { if (c.isActive) c.resume(cfi) }
            }
            tm.listen(listener, PhoneStateListener.LISTEN_CALL_FORWARDING_INDICATOR)
        }
    } finally {
        listener?.let { tm.listen(it, PhoneStateListener.LISTEN_NONE) }
    }
}

@RequiresApi(31)
private class ForwardingCallback(private val c: CancellableContinuation<Boolean>) : TelephonyCallback(), TelephonyCallback.CallForwardingIndicatorListener {
    override fun onCallForwardingIndicatorChanged(cfi: Boolean) { if (c.isActive) c.resume(cfi) }
}

private val DIRECT = Executor { it.run() }

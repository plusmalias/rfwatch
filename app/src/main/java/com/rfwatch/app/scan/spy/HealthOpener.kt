package com.rfwatch.app.scan.spy

import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import com.rfwatch.core.cs.spy.HealthCheck
import com.rfwatch.core.cs.spy.HealthIntent
import com.rfwatch.core.cs.spy.HealthIntents

internal fun HealthIntent.toIntent(): Intent = Intent().also { i ->
    i.action = action
    component?.let { i.component = ComponentName.unflattenFromString(it) }
    data?.let { i.data = Uri.parse(it) }
    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
}

/** Opens the first screen this phone has for [check]. False: none opened, so point to the words in the check instead. */
fun openHealthScreen(context: Context, check: HealthCheck): Boolean = HealthIntents.intents(check).any { target ->
    try {
        context.startActivity(target.toIntent())
        true
    } catch (e: ActivityNotFoundException) {
        false
    } catch (e: SecurityException) { // some makers have the screen but keep it to themselves
        false
    }
}

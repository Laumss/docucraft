package me.laumss.docucraft.common

import android.content.*
import android.os.Build

/** One in-process receiver per action, even after RN recreates the module. */
internal class HostBroadcast(private val action: String) {
    private var receiver: BroadcastReceiver? = null
    private var registeredApp: Context? = null

    @Synchronized fun register(context: Context, receive: (Context, Intent) -> Unit): Boolean {
        val app = context.applicationContext
        if (receiver != null && registeredApp === app) return true
        val r = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action == action) receive(app,intent)
            }
        }
        return runCatching {
            if (Build.VERSION.SDK_INT >= 33) app.registerReceiver(r,IntentFilter(action),Context.RECEIVER_NOT_EXPORTED)
            else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                app.registerReceiver(r,IntentFilter(action))
            }
            receiver = r
            registeredApp = app
            true
        }.getOrElse { AppLog.e("Broadcast","Cannot register $action",it); false }
    }
}

internal fun Context.status(action: String, reason: String, extras: Intent.() -> Unit = {}) {
    runCatching {
        sendBroadcast(Intent(action).setPackage(packageName).putExtra("version","1")
            .putExtra("reason",reason).apply(extras))
    }.onFailure { AppLog.e("Broadcast","Cannot send $reason",it) }
}

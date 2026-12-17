package dev.smartwheel

import android.app.Application
import android.app.BroadcastOptions
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import java.util.UUID

/** Stable across wheel protocol updates. A probe never requests a restart. */
internal object SystemUiRestart {
    const val ACTION = ModuleLink.PACKAGE + ".SYSTEM_UI_RESTART_V1"
    const val PROBE = 1
    const val REQUEST = 2
    const val DENIED = 3
    const val TOO_SOON = 4
    const val TIMEOUT = 20_000L

    fun send(context: Context, instance: String?, callback: (Int,String?) -> Unit) {
        val mode = if (instance == null) PROBE else REQUEST
        val intent = Intent(ACTION).setPackage(ModuleLink.SYSTEM)
            .addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
            .putExtra("mode",mode).putExtra("instance",instance)
            .putExtra("issued",SystemClock.elapsedRealtime())
        val options = BroadcastOptions.makeBasic().setShareIdentityEnabled(true).toBundle()
        try {
            context.sendOrderedBroadcast(intent,"android.permission.INTERNAL_SYSTEM_WINDOW",options,
                object : BroadcastReceiver() {
                    override fun onReceive(context: Context, intent: Intent) {
                        callback(resultCode,resultData)
                    }
                }, Handler(Looper.getMainLooper()),0,null,null)
        } catch (_: RuntimeException) {
            callback(DENIED,null)
        }
    }

    fun reconnected(before: String, current: String?) =
        before.isNotBlank() && !current.isNullOrBlank() && current != before
}

internal class RestartGate(private val instance: String) {
    private var accepted = false

    fun authorize(requested: String?, elapsed: Long, uptime: Long): Int {
        if (accepted || requested != instance || elapsed !in 0L..3000L) return SystemUiRestart.DENIED
        if (uptime < 30_000L) return SystemUiRestart.TOO_SOON
        accepted = true
        return SystemUiRestart.REQUEST
    }

    companion object {
        fun hostMatches(pkg: String, process: String, uid: Int, expectedUid: Int) =
            pkg == ModuleLink.SYSTEM && process == ModuleLink.SYSTEM && uid == expectedUid && uid > 0

        fun senderMatches(pkg: String?, uid: Int, expectedUid: Int) =
            pkg == ModuleLink.PACKAGE && uid == expectedUid && uid > 0
    }
}

/** Registered only after the module's firmware, SystemUI version and LSPosed checks. */
internal class SystemUiRestartReceiver(private val app: Application) : BroadcastReceiver() {
    private val instance = UUID.randomUUID().toString()
    private val gate = RestartGate(instance)
    private val main = Handler(Looper.getMainLooper())

    fun attach() {
        if (isHost()) app.registerReceiver(this,IntentFilter(SystemUiRestart.ACTION),
            ModuleLink.PERMISSION,main,Context.RECEIVER_EXPORTED)
    }

    private fun isHost() = RestartGate.hostMatches(app.packageName,Process.myProcessName(),
        Process.myUid(),app.packageManager.getPackageUid(ModuleLink.SYSTEM,0))

    private fun interactive() = app.getSystemService(PowerManager::class.java).isInteractive &&
        !app.getSystemService(KeyguardManager::class.java).isKeyguardLocked

    override fun onReceive(context: Context, intent: Intent) {
        if (!isOrderedBroadcast || intent.action != SystemUiRestart.ACTION ||
            intent.`package` != ModuleLink.SYSTEM) return
        resultCode = SystemUiRestart.DENIED
        runCatching {
            if (!isHost() || !RestartGate.senderMatches(sentFromPackage,sentFromUid,
                    app.packageManager.getPackageUid(ModuleLink.PACKAGE,0))) return
            when (intent.getIntExtra("mode",0)) {
                SystemUiRestart.PROBE -> {
                    resultCode = SystemUiRestart.PROBE
                    resultData = instance
                }
                SystemUiRestart.REQUEST -> {
                    if (!interactive()) return
                    val issued = intent.getLongExtra("issued",-1)
                    val now = SystemClock.elapsedRealtime()
                    if (issued < 0) return
                    resultCode = gate.authorize(intent.getStringExtra("instance"),now-issued,
                        now-Process.getStartElapsedRealtime())
                    if (resultCode != SystemUiRestart.REQUEST) return
                    // Finish the ordered broadcast first. No caller-supplied PID or command.
                    main.postDelayed({
                        runCatching {
                            if (SystemClock.elapsedRealtime()-issued in 0L..4000L && isHost() && interactive())
                                Process.killProcess(Process.myPid())
                        }
                    },300)
                }
            }
        }
    }
}

package dev.smartwheel

import android.content.*
import android.app.PendingIntent
import android.os.Handler
import android.os.Looper

object ModuleLink {
    const val PACKAGE = "dev.smartwheel.xp"
    const val SYSTEM = "com.android.systemui"
    const val ACTION = "$PACKAGE.WHEEL_V7"
    const val PERMISSION = "$PACKAGE.CONTROL"
    const val OFF = 1
    const val TEST = 2
    const val LIVE = 3
    const val CHECK = 4
    const val PASSED = 5
    const val FAILED = 6
    const val SHOW = 7
    const val STATUS = 8

    fun prefs(ctx: Context) = ctx.getSharedPreferences("wheel",Context.MODE_PRIVATE)
    fun enabled(ctx: Context) = prefs(ctx).all["dragEnabled"] == true && verified(ctx)
    fun verified(ctx: Context): Boolean {
        val saved = prefs(ctx).all
        return saved["tested3"] == android.os.Build.FINGERPRINT && saved["channel"] in listOf(0,1)
    }
    fun savedMode(ctx: Context) = if (enabled(ctx)) LIVE else OFF

    fun send(ctx: Context, mode: Int = savedMode(ctx), reply: (Int) -> Unit = {}) =
        exchange(ctx,mode,0) { code,_ -> reply(code) }

    fun exchange(ctx: Context, mode: Int, up: Long, reply: (Int,String?) -> Unit) {
        val config = ConfigRepository(ctx)
        val message = Intent(ACTION).setPackage(SYSTEM).addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
            .putExtra("mode",mode).putExtra("up",up)
            .putExtra("channel",prefs(ctx).all["channel"] as? Int ?: -1)
            .putExtra("distance",config[Option.DISTANCE])
            .putExtra("angle",config[Option.ANGLE])
            .putExtra("corner",config[Option.CORNER])
            .putExtra("tip",config[Option.TIP])
            .putExtra("offset",config[Option.OFFSET])
            .putExtra("exclude",(prefs(ctx).all["exclude"] as? Set<*>)?.filterIsInstance<String>()?.toTypedArray())
        if (mode == LIVE || mode == SHOW) {
            val ids = CommonAppsRepository(ctx).ids()
            message.putExtra("apps",ids.toTypedArray())
            for (key in Option.entries) message.putExtra(key.name,config[key])
            for ((i,id) in ids.withIndex()) {
                val component = ComponentName.unflattenFromString(id) ?: continue
                message.putExtra("launch$i", PendingIntent.getActivity(ctx,0,
                    Intent.makeMainActivity(component).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED),PendingIntent.FLAG_IMMUTABLE))
            }
            message.putExtra("pick",PendingIntent.getActivity(ctx,1,
                Intent(ctx,AppsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),PendingIntent.FLAG_IMMUTABLE))
        }
        ctx.sendOrderedBroadcast(message,"android.permission.INTERNAL_SYSTEM_WINDOW",
            object: BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    // An old SystemUI process can still have the previous module in memory.
                    if (resultCode == 0) {
                        for (legacy in listOf("SYNC3","WHEEL_V1","WHEEL_V2","WHEEL_V3","WHEEL_V4","WHEEL_V5","WHEEL_V6")) ctx.sendOrderedBroadcast(Intent("$PACKAGE.$legacy").setPackage(SYSTEM)
                            .putExtra("mode",OFF),"android.permission.INTERNAL_SYSTEM_WINDOW")
                    }
                    reply(resultCode,resultData)
                }
            },Handler(Looper.getMainLooper()),0,null,null)
    }
}

class RestoreReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == ModuleLink.ACTION && ModuleLink.enabled(context)) ModuleLink.send(context)
    }
}
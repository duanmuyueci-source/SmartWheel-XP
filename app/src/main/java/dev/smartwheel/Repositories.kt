package dev.smartwheel

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import java.util.concurrent.Executors

class ConfigRepository(context: Context) : WheelOptions {
    private val prefs = context.getSharedPreferences("wheel", Context.MODE_PRIVATE)
    override operator fun get(key: Option) = key.checked(prefs.all[key.name] as? Int)
    operator fun set(key: Option, value: Int) {
        prefs.edit().putInt(key.name,key.checked(value)).apply()
    }
    fun reset() = prefs.edit().clear().apply()
}

data class App(val id: String, val label: String, val icon: Drawable, val canReplaceAlias: Boolean = true) {
    val pkg get() = id.substringBefore('/')
}

class CommonAppsRepository(context: Context) {
    private val prefs = context.getSharedPreferences("wheel", Context.MODE_PRIVATE)
    private val config = ConfigRepository(context)
    fun ids() = (prefs.all["favorites"] as? String).orEmpty().split('|')
        .filter { ComponentName.unflattenFromString(it) != null }.distinct().take(config[Option.LIMIT])
    fun save(ids: List<String>) {
        require(ids.size <= config[Option.LIMIT])
        prefs.edit().putString("favorites",ids.distinct().joinToString("|")).apply()
    }
    fun selected(catalog: List<App>): List<App> {
        val index = catalog.associateBy { it.id }
        val before = ids()
        val packages = catalog.groupBy { it.pkg }
        val selection = before.mapNotNull { id ->
            index[id] ?: packages[id.substringBefore('/')]?.singleOrNull()?.takeIf { it.canReplaceAlias }
        }.distinctBy { it.id }
        // A package query can temporarily return nothing. Don't wipe the pool on failure.
        val after = selection.map { it.id }
        if (catalog.isNotEmpty() && after != before) save(after)
        return selection
    }
}

object AppCatalogRepository {
    private val worker = Executors.newSingleThreadExecutor()
    fun load(activity: Activity, only: Set<String>? = null, done: (List<App>?) -> Unit) {
        val pm = activity.packageManager
        val saved = CommonAppsRepository(activity).ids().toSet()
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val excluded = setOf(activity.packageName,"android","com.android.systemui",
            "com.android.permissioncontroller","com.google.android.permissioncontroller")
        worker.execute {
            val result = runCatching {
                val ambiguous = mutableSetOf<String>()
                pm.queryIntentActivities(intent,PackageManager.MATCH_ALL)
                    .filter {
                        val info = it.activityInfo
                        info.exported && info.enabled && info.applicationInfo.enabled &&
                            info.packageName !in excluded && info.permission.isNullOrEmpty() &&
                            (only == null || ComponentName(info.packageName,info.name).flattenToString() in only)
                    }
                    .groupBy { it.activityInfo.packageName }
                    .map { (pkg, choices) ->
                        choices.singleOrNull() ?: choices.firstOrNull {
                            ComponentName(pkg,it.activityInfo.name).flattenToString() in saved
                        } ?: run {
                            val main = pm.getLaunchIntentForPackage(pkg)?.component
                            choices.firstOrNull { ComponentName(pkg,it.activityInfo.name) == main }
                                ?: choices.first().also { ambiguous.add(pkg) }
                        }
                    }
                    .map {
                        val ai = it.activityInfo
                        App(ComponentName(ai.packageName,ai.name).flattenToString(),
                            it.loadLabel(pm).toString(), it.loadIcon(pm), ai.packageName !in ambiguous)
                    }.sortedBy { it.label.lowercase() }
            }.getOrNull()
            activity.runOnUiThread {
                if (!activity.isFinishing && !activity.isDestroyed) done(result)
            }
        }
    }
}
package dev.smartwheel

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Bundle
import android.view.*
import android.widget.*
import kotlin.math.roundToInt

internal val ink = Color.rgb(236,244,255)
internal val muted = Color.rgb(165,188,213)
internal val sky = Color.rgb(116,215,255)
internal val mint = Color.rgb(102,231,200)
internal val panel = Color.rgb(21,35,55)
internal val slab = Color.rgb(31,52,78)
internal val blue = Color.rgb(44,111,203)
internal fun Context.dp(n: Int) = (n * resources.displayMetrics.density).roundToInt()
internal fun Context.shape(color: Int, radius: Int = 16) = GradientDrawable().also {
    it.cornerRadius = dp(radius).toFloat()
    it.setColor(color)
}
internal fun View.tap(action: () -> Unit) {
    background = RippleDrawable(ColorStateList.valueOf(0x2affffff), background, context.shape(Color.WHITE))
    isFocusable = true
    setOnClickListener { action() }
}

open class Screen : Activity() {
    protected val config by lazy { ConfigRepository(this) }
    protected val pool by lazy { CommonAppsRepository(this) }
    protected val root by lazy { column() }
    protected val body by lazy { column().apply { pad(18,12) } }

    protected fun View.pad(x: Int, y: Int) = setPadding(dp(x),dp(y),dp(x),dp(y))
    protected fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    protected fun row() = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
    protected fun LinearLayout.put(v: View, width: Int = -1, height: Int = -2, gap: Int = 0, weight: Float = 0f) {
        addView(v,LinearLayout.LayoutParams(if (width>0) dp(width) else width,if (height>0) dp(height) else height,weight).apply {
            if (orientation == LinearLayout.VERTICAL) topMargin = dp(gap) else leftMargin = dp(gap)
        })
    }

    protected fun label(s: String, size: Int = 15, color: Int = ink, bold: Boolean = false) =
        TextView(this).apply {
            text = s
            textSize = size.toFloat()
            setTextColor(color)
            if (bold) setTypeface(typeface,Typeface.BOLD)
            setLineSpacing(0f,1.08f)
        }

    protected fun button(s: String, fill: Int = slab, action: () -> Unit) =
        label(s,15,ink,true).apply {
            gravity = Gravity.CENTER
            minimumHeight = dp(48)
            pad(6,8)
            background = shape(fill,14)
            tap(action)
        }

    protected fun card() = column().apply {
        background = shape(panel,21)
        pad(16,16)
    }
    protected fun note(s: String) = Toast.makeText(this,s,Toast.LENGTH_SHORT).show()
    protected inline fun <reified T: Activity> go() = startActivity(Intent(this,T::class.java))

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        @Suppress("DEPRECATION")
        window.setDecorFitsSystemWindows(false)
        root.setOnApplyWindowInsetsListener { v,i ->
            val safe = i.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
            v.setPadding(safe.left,safe.top,safe.right,safe.bottom)
            i
        }
        setContentView(root)
    }

    private var localPanel: WheelPanel? = null

    protected fun openWheel() {
        ModuleLink.send(this,ModuleLink.SHOW) { reply ->
            if (isFinishing || isDestroyed || !hasWindowFocus() || reply == ModuleLink.SHOW) return@send
            // Same bounded panel, attached to settings only if SystemUI isn't connected.
            AppCatalogRepository.load(this,pool.ids().toSet()) { catalog ->
                if (!hasWindowFocus()) return@load
                val apps = catalog.orEmpty().associateBy { it.id }
                val panel = WheelPanel(this,WindowManager.LayoutParams.TYPE_APPLICATION_PANEL,false)
                localPanel?.hide()
                localPanel = panel
                runCatching {
                    panel.show(pool.ids().mapNotNull(apps::get),config,false,panel::hide) {
                        panel.hide()
                        if (it == null) go<AppsActivity>() else note("请先在 LSPosed 加载新版模块以使用小窗")
                    }
                }.onFailure { panel.hide(); note("暂时无法显示轮盘") }
            }
        }
    }

    override fun onPause() {
        localPanel?.hide()
        super.onPause()
    }

    protected fun header(title: String) {
        root.put(row().apply {
            pad(14,6)
            put(button("‹") { finish() }.apply { textSize = 22f; contentDescription = "返回"; pad(0,0) },48,48)
            put(label(title,21,ink,true),0,-2,14,1f)
        })
    }
    protected fun scroll() {
        root.put(ScrollView(this).also { it.addView(body) },-1,0,0,1f)
    }
    protected fun choices(items: List<String>, selected: Int, choose: (Int) -> Boolean) = row().apply {
        fun highlight(active: Int) {
            for (i in items.indices) {
                val view = getChildAt(i)
                view.isSelected = i == active
                view.background = shape(if (view.isSelected) blue else slab,13)
            }
        }
        items.forEachIndexed { i,text ->
            put(button(text) { if (choose(i)) highlight(i) },0,-2,if (i==0) 0 else 6,1f)
        }
        highlight(selected)
    }
}
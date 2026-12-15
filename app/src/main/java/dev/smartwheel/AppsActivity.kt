package dev.smartwheel

import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.text.TextUtils
import android.view.*
import android.widget.*
import dev.smartwheel.Option.LIMIT

class AppsActivity : Screen() {
    private val list by lazy { ListView(this).apply { dividerHeight = dp(4) } }
    private val search by lazy { EditText(this).apply {
        hint = "搜索应用名或包名"
        setSingleLine()
        textSize = 16f
        background = shape(panel)
        pad(14,8)
    } }
    private val hint by lazy { label("正在读取可启动应用…",13,muted) }
    private var apps = listOf<App>()
    private val chosen = mutableListOf<App>()
    private var rows = listOf<App>()
    private val exclusions by lazy { intent.getBooleanExtra("exclude",false) }
    private val blocked by lazy { ModuleLink.prefs(this).getStringSet("exclude",emptySet()).orEmpty().toMutableSet() }
    private var manage = false
    private var ready = false
    private var dropIndex = -1

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        header(if (exclusions) "按应用禁用" else "常用应用")
        manage = state?.getBoolean("manage") ?: pool.ids().isNotEmpty()
        root.put(body)
        if (exclusions) manage = false
        val caps = listOf(8,12,16,20)
        if (!exclusions) body.put(choices(listOf("添加应用","已选与排序"),if (manage) 1 else 0) {
            manage = it == 1
            refresh()
            list.setSelection(0)
            true
        })
        if (!exclusions) body.put(row().apply {
            put(label("上限",14,muted),-2)
            put(choices(caps.map(Int::toString),caps.indexOf(config[LIMIT])) {
                if (pool.ids().size > caps[it]) {
                    note("请先移除多余的应用")
                    false
                } else {
                    config[LIMIT] = caps[it]
                    refresh()
                    true
                }
            },0,-2,10,1f)
        },gap=10)
        body.put(search,-1,48,10)
        body.put(hint,gap=10)
        search.addTextChangedListener(object: TextWatcher {
            override fun afterTextChanged(s: Editable?) { refresh() }
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
        })
        root.put(list,-1,0,0,1f)
        list.pad(18,0)
        list.adapter = adapter
        list.setOnDragListener { _,e ->
            val from = e.localState as? Int
            if (!manage || from == null || from !in chosen.indices) return@setOnDragListener false
            when (e.action) {
                DragEvent.ACTION_DRAG_LOCATION -> {
                    val next = list.pointToPosition(list.width/2,e.y.toInt())
                    if (next != dropIndex) {
                        dropIndex = next
                        adapter.notifyDataSetChanged()
                    }
                    if (e.y < dp(42)) list.smoothScrollBy(-dp(52),120)
                    if (e.y > list.height - dp(42)) list.smoothScrollBy(dp(52),120)
                }
                DragEvent.ACTION_DROP -> {
                    val to = list.pointToPosition(list.width/2,e.y.toInt())
                    if (to in chosen.indices) {
                        chosen.add(to,chosen.removeAt(from))
                        save()
                    }
                }
                DragEvent.ACTION_DRAG_ENDED -> {
                    dropIndex = -1
                    adapter.notifyDataSetChanged()
                }
            }
            true
        }
        refresh()
    }

    override fun onSaveInstanceState(out: Bundle) {
        out.putBoolean("manage",manage)
        super.onSaveInstanceState(out)
    }

    override fun onResume() {
        super.onResume()
        AppCatalogRepository.load(this) {
            if (it == null) {
                hint.text = "读取失败，请返回后重试"
            } else {
                apps = it
                chosen.clear()
                chosen.addAll(pool.selected(it))
                ready = true
                refresh()
            }
        }
    }

    private fun save() {
        pool.save(chosen.map { it.id })
        if (ModuleLink.enabled(this)) ModuleLink.send(this)
        refresh()
    }
    private fun refresh() {
        search.visibility = if (manage) View.GONE else View.VISIBLE
        if (!ready) return
        val query = search.text.toString().trim()
        rows = if (manage) chosen.toList() else apps.filter {
            it.label.contains(query,true) || it.pkg.contains(query,true)
        }
        val description = when {
            exclusions -> "在标记的应用中停用全局斜滑"
            manage && rows.isEmpty() -> "请到“添加应用”选择应用"
            manage -> "长按应用图标或名称，拖动排序"
            rows.isEmpty() -> "未找到可用应用"
            else -> "只显示有桌面入口的应用"
        }
        hint.text = getString(R.string.pool_hint,chosen.size,config[LIMIT],description)
        adapter.notifyDataSetChanged()
    }

    private val adapter = object: BaseAdapter() {
        override fun getCount() = rows.size
        override fun getItem(position: Int) = rows[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val app = rows[position]
            val selected = app in chosen
            return row().apply {
                background = shape(if (position == dropIndex) blue else panel)
                pad(10,8)
                val info = row().apply {
                    put(ImageView(context).apply { setImageDrawable(app.icon) },40,40)
                    put(column().apply {
                        for ((text,size) in listOf(app.label to 15,app.pkg to 11)) {
                            put(label(text,size,if (size==15) ink else muted).apply {
                                setSingleLine()
                                ellipsize = TextUtils.TruncateAt.END
                            })
                        }
                    },0,-2,10,1f)
                }
                put(info,0,52,0,1f)
                if (exclusions) {
                    val excluded = app.pkg in blocked
                    put(button(if (excluded) "已禁用" else "可呼出", if (excluded) blue else slab) {
                        if (!blocked.remove(app.pkg)) blocked.add(app.pkg)
                        ModuleLink.prefs(context).edit().putStringSet("exclude",blocked.toSet()).apply()
                        ModuleLink.send(context)
                        refresh()
                    },74,48,6)
                    return@apply
                }
                if (manage) {
                    info.setOnLongClickListener {
                        it.startDragAndDrop(null,View.DragShadowBuilder(it),position,0)
                    }
                    put(button("置顶") {
                        chosen.remove(app)
                        chosen.add(0,app)
                        save()
                        list.setSelection(0)
                    },54,48,4)
                }
                put(button(if (selected) "移除" else "添加",if (selected) slab else blue) {
                    when {
                        chosen.remove(app) -> save()
                        chosen.size >= config[LIMIT] -> note("已达上限，请调整上限或先移除应用")
                        else -> { chosen.add(app); save() }
                    }
                },54,48,6)
            }
        }
    }
}
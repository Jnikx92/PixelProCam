package com.nico.pixelprocam

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.AttributeSet
import android.view.Gravity
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** Una riga delle impostazioni: un nome e poche scelte, tutte in vista. */
class SettingRow(val title: String, val options: List<String>, val chosen: Int, val enabled: Boolean = true, val pick: (Int) -> Unit)

/** Un interruttore della pagina "Altro". */
class SettingSwitch(val title: String, val detail: String, val glyph: Glyph, val on: Boolean, val enabled: Boolean = true, val flip: (Boolean) -> Unit)

private fun View.px(value: Float) = (value * resources.displayMetrics.density + 0.5f).toInt()

private fun View.words(size: Float, weight: Int, ink: Int) = TextView(context).apply {
    textSize = size
    typeface = Fonts.weight(weight)
    Fonts.round(paint)
    setTextColor(ink)
    includeFontPadding = false
    maxLines = 1
    ellipsize = TextUtils.TruncateAt.END
}

/** Fondo di una riga: angoli larghi solo in cima e in fondo al gruppo, come nelle impostazioni del Pixel. */
private fun View.plate(color: Int, first: Boolean, last: Boolean) = GradientDrawable().apply {
    setColor(color)
    val top = px(if (first) 26f else 10f).toFloat()
    val low = px(if (last) 26f else 10f).toFloat()
    cornerRadii = floatArrayOf(top, top, top, top, low, low, low, low)
}

private fun LinearLayout.restack(color: Int) {
    for (i in 0 until childCount) {
        val child = getChildAt(i)
        child.background = child.plate(color, i == 0, i == childCount - 1)
        (child.layoutParams as LinearLayout.LayoutParams).topMargin = if (i == 0) 0 else px(3f)
    }
}

/** Tasto largo con una parola. */
class WordButton(context: Context) : FrameLayout(context) {
    private val group = ConnectedGroup(context)
    var onTap: (() -> Unit)? = null

    init {
        group.pad = 17f
        group.onPick = { onTap?.invoke() }
        addView(group, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    /** [fill]: larghezza in dp di tutto il tasto. */
    fun dress(colors: PhoneColors, word: String, tall: Float, size: Float, strong: Boolean, onPanel: Boolean, fill: Float) {
        group.colors = colors
        group.tall = tall
        group.textSize = size
        group.onPanel = onPanel
        group.least = fill
        group.setItems(listOf(ConnectedGroup.Item(word, word)), if (strong) 0 else -1)
    }
}

/** Il pannello delle impostazioni: solo quelle che servono nella modalità in uso, al posto dei tasti. */
class SettingsSheet @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : FrameLayout(context, attrs) {
    private class Line(val title: String, val view: LinearLayout, val name: TextView, val group: ConnectedGroup)

    private val stack = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val lines = ArrayList<Line>()
    private val manual = WordButton(context)
    private val more = WordButton(context)
    private val done = WordButton(context)
    private var rows: List<SettingRow> = emptyList()

    var onManual: (() -> Unit)? = null
    var onMore: (() -> Unit)? = null
    var onDone: (() -> Unit)? = null
    var colors = PhoneColors.first(context)
        set(value) { field = value; dress() }

    init {
        isClickable = true
        setBackgroundColor(0xFF000000.toInt())
        val scroll = ScrollView(context).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(stack, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
        addView(scroll, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT).apply {
            setMargins(px(8f), px(6f), px(8f), px(76f))
        })
        val keys = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        for (b in listOf(manual, more, done)) keys.addView(b, LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply { if (b !== manual) leftMargin = px(6f) })
        addView(keys, LayoutParams(LayoutParams.MATCH_PARENT, px(46f), Gravity.BOTTOM).apply { setMargins(px(8f), 0, px(8f), px(24f)) })
        manual.onTap = { onManual?.invoke() }
        more.onTap = { onMore?.invoke() }
        done.onTap = { onDone?.invoke() }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        post { dress(); fit() }
    }

    /** Le righe si stringono un filo, prima di dover scorrere. */
    private fun fit() {
        val room = getChildAt(0).height
        if (lines.isEmpty() || room <= 0) return
        val tall = ((room - px(3f) * (lines.size - 1)) / lines.size).coerceIn(px(42f), px(47f))
        for (l in lines) if (l.view.layoutParams.height != tall) {
            l.view.layoutParams.height = tall
            l.view.requestLayout()
        }
    }

    private fun dress() {
        val wide = (width / resources.displayMetrics.density - 28f) / 3f
        if (wide <= 0f) return
        manual.dress(colors, "Manuale", 46f, 15f, strong = false, onPanel = false, fill = wide)
        more.dress(colors, "Altro", 46f, 15f, strong = false, onPanel = false, fill = wide)
        done.dress(colors, "Fatto", 46f, 15f, strong = true, onPanel = false, fill = wide)
        for (l in lines) { l.name.setTextColor(colors.text); l.group.colors = colors }
        stack.restack(colors.panel)
    }

    /** Lo spazio sotto i tasti in fondo, dove passa la barra di navigazione. */
    fun setFloor(pixels: Int) {
        val keys = getChildAt(1)
        val scroll = getChildAt(0)
        val low = pixels + px(10f)
        (keys.layoutParams as LayoutParams).bottomMargin = low
        (scroll.layoutParams as LayoutParams).bottomMargin = low + px(52f)
        keys.requestLayout()
    }

    fun show(next: List<SettingRow>) {
        rows = next
        val same = lines.size == next.size && lines.indices.all { lines[it].title == next[it].title }
        if (!same) {
            stack.removeAllViews()
            lines.clear()
            next.forEachIndexed { i, row ->
                val name = words(16f, 600, colors.text).apply { text = row.title }
                val group = ConnectedGroup(context).apply {
                    tall = 36f; pad = 12f; least = 40f; inner = 11f; textSize = 14f; onPanel = true
                    colors = this@SettingsSheet.colors
                    setPadding(0, px(3f), 0, px(3f))
                    onPick = { k -> rows.getOrNull(i)?.pick?.invoke(k) }
                }
                val line = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(px(20f), 0, px(7f), 0)
                    addView(name, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
                    addView(group, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
                }
                stack.addView(line, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, px(47f)))
                lines.add(Line(row.title, line, name, group))
            }
            stack.restack(colors.panel)
        }
        next.forEachIndexed { i, row ->
            val l = lines[i]
            l.group.setItems(row.options.map { ConnectedGroup.Item(it, "${row.title}: $it") }, row.chosen)
            l.group.isEnabled = row.enabled
            l.name.alpha = if (row.enabled) 1f else 0.5f
        }
        fit()
    }
}

/** La pagina "Altro": le scelte che si fanno una volta sola. */
class MorePage @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : FrameLayout(context, attrs) {
    private class Line(val title: String, val row: LinearLayout, val name: TextView, val detail: TextView, val switch: SwitchView)

    private val list = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val head = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    private val back = RoundButton(context).apply { glyph = Glyphs.back; glyphSize = 24f; contentDescription = "Indietro" }
    private val title = words(23f, 600, 0xFFFFFFFF.toInt()).apply { text = "Altre impostazioni" }
    private val first = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val second = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val volumeRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    private val volumeName = words(16f, 600, 0xFFFFFFFF.toInt()).apply { text = "Tasti volume" }
    private val volume = ConnectedGroup(context).apply { tall = 36f; pad = 12f; least = 40f; inner = 11f; textSize = 14f; onPanel = true }
    private val reportRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    private val reportName = words(16f, 600, 0xFFFFFFFF.toInt()).apply { text = "Diagnostica" }
    private val report = WordButton(context)
    private val version = words(13f, 500, 0xFFFFFFFF.toInt()).apply { gravity = Gravity.CENTER; maxLines = 2 }
    private val lines = ArrayList<Line>()
    private var switches: List<SettingSwitch> = emptyList()

    var onBack: (() -> Unit)? = null
    var onVolume: ((Int) -> Unit)? = null
    var onReport: (() -> Unit)? = null
    var colors = PhoneColors.first(context)
        set(value) { field = value; dress() }

    init {
        isClickable = true
        val scroll = ScrollView(context).apply {
            isVerticalScrollBarEnabled = false
            isFillViewport = true
            clipToPadding = false
            addView(list, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
        addView(scroll, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        head.addView(back, LinearLayout.LayoutParams(px(48f), px(48f)))
        head.addView(title, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = px(14f) })
        list.addView(head, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, px(56f)))
        list.addView(first, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = px(12f) })
        list.addView(second, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = px(12f) })
        volumeRow.setPadding(px(20f), 0, px(9f), 0)
        volumeRow.addView(volumeName, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        volumeRow.addView(volume, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        second.addView(volumeRow, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, px(54f)))
        reportRow.setPadding(px(20f), 0, px(9f), 0)
        reportRow.addView(reportName, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        reportRow.addView(report, LinearLayout.LayoutParams(px(104f), px(36f)))
        second.addView(reportRow, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, px(54f)))
        list.addView(version, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = px(18f); bottomMargin = px(18f) })
        back.setOnClickListener { onBack?.invoke() }
        volume.onPick = { onVolume?.invoke(it) }
        report.onTap = { onReport?.invoke() }
        dress()
    }

    fun setEdges(top: Int, bottom: Int) = list.setPadding(px(12f), top + px(4f), px(12f), bottom + px(12f))

    private fun dress() {
        setBackgroundColor(colors.ground)
        back.colors = colors
        volume.colors = colors
        report.dress(colors, "Condividi", 36f, 14f, strong = false, onPanel = true, fill = 104f)
        title.setTextColor(colors.text)
        for (t in listOf(volumeName, reportName)) t.setTextColor(colors.text)
        version.setTextColor(colors.faint)
        for (l in lines) { l.name.setTextColor(colors.text); l.detail.setTextColor(colors.faint); l.switch.colors = colors }
        first.restack(colors.panel)
        second.restack(colors.panel)
    }

    fun show(next: List<SettingSwitch>, volumeOptions: List<String>, volumeChosen: Int, about: String) {
        switches = next
        val same = lines.size == next.size && lines.indices.all { lines[it].title == next[it].title }
        if (!same) {
            first.removeAllViews()
            lines.clear()
            next.forEachIndexed { i, item ->
                val icon = object : View(context) {
                    override fun onDraw(canvas: android.graphics.Canvas) = item.glyph.draw(canvas, width / 2f, height / 2f, px(24f).toFloat(), colors.faint)
                }
                val name = words(16f, 600, colors.text).apply { text = item.title }
                val detail = words(13f, 500, colors.faint).apply { text = item.detail }
                val switch = SwitchView(context).apply { colors = this@MorePage.colors; on = item.on; importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }
                val text = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(name)
                    addView(detail, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = px(3f) })
                }
                val row = object : LinearLayout(context) {
                    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
                        super.onInitializeAccessibilityNodeInfo(info)
                        info.className = android.widget.Switch::class.java.name
                        info.isCheckable = true
                        info.isChecked = switch.on
                    }
                }.apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(px(16f), 0, px(16f), 0)
                    addView(icon, LinearLayout.LayoutParams(px(24f), px(24f)))
                    addView(text, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = px(16f); rightMargin = px(12f) })
                    addView(switch)
                    contentDescription = item.title
                    setOnClickListener { switches.getOrNull(i)?.let { s -> if (s.enabled) s.flip(!s.on) } }
                }
                first.addView(row, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, px(60f)))
                lines.add(Line(item.title, row, name, detail, switch))
            }
            first.restack(colors.panel)
        }
        next.forEachIndexed { i, item ->
            lines[i].switch.on = item.on
            lines[i].detail.text = item.detail
            lines[i].row.alpha = if (item.enabled) 1f else 0.5f
        }
        volume.setItems(volumeOptions.map { ConnectedGroup.Item(it, "Tasti volume: $it") }, volumeChosen)
        version.text = about
    }

    override fun onInterceptTouchEvent(ev: android.view.MotionEvent) = false

}

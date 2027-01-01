/*
 * SPDX-FileCopyrightText: The PenguinOS Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.launcher3.today

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlertDialog
import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.RuntimeShader
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.provider.CalendarContract
import android.provider.Settings
import android.text.TextUtils
import android.util.SizeF
import android.view.Gravity
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.android.internal.util.custom.OmniJawsClient
import com.android.launcher3.Insettable
import com.android.launcher3.Launcher
import com.android.launcher3.R
import com.android.launcher3.util.Executors.MAIN_EXECUTOR
import com.android.launcher3.util.Executors.THREAD_POOL_EXECUTOR
import com.android.launcher3.util.WallpaperBackdrop
import kotlin.math.abs

@SuppressLint("ViewConstructor")
class TodayPage(private val launcher: Launcher, private val overlay: TodayOverlay) : FrameLayout(launcher), Insettable {
    private val density = resources.displayMetrics.density
    private val slop = ViewConfiguration.get(launcher).scaledTouchSlop
    val data = TodayData(launcher) { update() }
    private val host = AppWidgetHost(launcher, HOST_ID)
    private val widgets = AppWidgetManager.getInstance(launcher)
    private val items = TodayPrefs.load(launcher)
    private val tiles = HashMap<View, TodayPrefs.Item>()
    private val grid = TodayGrid(launcher, { order -> save(order) }, { remove(it) })
    private val column = LinearLayout(launcher).apply { orientation = LinearLayout.VERTICAL; clipChildren = false; clipToPadding = false }
    private val scroller = Scroller()
    private val editPill = pill(R.string.today_edit) { edit(true) }
    private val donePill = pill(R.string.today_done) { edit(false) }
    private val addPill = pill(R.string.today_add) { showSheet() }
    private var sheet: View? = null
    private val insets = Rect()
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val whole = RectF()
    private var progress = 0f
    private val node = RenderNode("today")
    private val topNode = RenderNode("todayTop")
    private val shader = RuntimeShader(TOP_FADE)
    private var fade = 0

    private var downX = 0f
    private var downY = 0f
    private var closing = false
    private var pressed = false
    private var speed: VelocityTracker? = null
    private val longPress = Runnable { held() }

    init {
        clipChildren = false
        setWillNotDraw(false)
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        contentDescription = context.getString(R.string.today_page)
        column.addView(grid, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        column.addView(editPill, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, dp(34)).apply { gravity = Gravity.CENTER_HORIZONTAL })
        scroller.addView(column, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(scroller, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(addPill, LayoutParams(LayoutParams.WRAP_CONTENT, dp(34), Gravity.TOP or Gravity.START))
        addView(donePill, LayoutParams(LayoutParams.WRAP_CONTENT, dp(34), Gravity.TOP or Gravity.END))
        addPill.visibility = GONE
        donePill.visibility = GONE
        items.toList().forEach { item -> tile(item)?.let { grid.put(it, item.span); tiles[it] = item } }
        visibility = INVISIBLE
    }

    private fun dp(v: Int) = (v * density).toInt()

    private fun pill(text: Int, tap: () -> Unit) = TextView(launcher).apply {
        setText(text)
        setTextColor(0xFFFFFFFF.toInt())
        textSize = 15f
        gravity = Gravity.CENTER
        setPadding(dp(18), 0, dp(18), 0)
        background = GradientDrawable().apply { cornerRadius = 17 * density; setColor(0x40FFFFFF); setStroke(dp(1) / 2, 0x40FFFFFF) }
        setOnClickListener { tap() }
    }

    private fun tile(item: TodayPrefs.Item): View? = when (item.kind) {
        TodayPrefs.WIDGET -> widget(item)
        Kind.CALENDAR.name -> CalendarCard(launcher, data, ::askCalendar, ::go)
        Kind.WEATHER.name -> WeatherCard(launcher, data, ::go)
        Kind.STACK.name -> StackTile(launcher, data, listOf(
            BatteriesCard(launcher, data, ::go) to { true },
            MemoryCard(launcher, data, ::go) to { data.memory != null },
            MusicCard(launcher, data, ::go) to { data.song != null }))
        Kind.TIPS.name -> TipsCard(launcher, data, ::go)
        Kind.BATTERY.name -> BatteryCard(launcher, data, ::go)
        Kind.STOCKS.name -> StocksCard(launcher, data, ::go)
        Kind.SCREEN.name -> ScreenCard(launcher, data, ::go)
        else -> null
    }

    private fun widget(item: TodayPrefs.Item): View? {
        val info = widgets.getAppWidgetInfo(item.widgetId) ?: return null
        val view = host.createView(launcher.applicationContext, item.widgetId, info)
        view.setPadding(0, 0, 0, 0)
        val u = minOf(resources.displayMetrics.widthPixels / density, 520f) / SCREEN
        view.updateAppWidgetSize(android.os.Bundle(), listOf(SizeF(item.span.width * u, item.span.height * u)))
        return FrameLayout(launcher).apply {
            clipToOutline = true
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(v: View, outline: Outline) = outline.setRoundRect(0, 0, v.width, v.height, RADIUS * v.width / item.span.width)
            }
            addView(view, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        }
    }

    private fun update() {
        for (v in tiles.keys) if (v is StackTile) v.update() else if (v is Card) v.invalidate()
    }

    fun setProgress(p: Float) {
        progress = p
        visibility = if (p > 0f) VISIBLE else INVISIBLE
        slide()
        invalidate()
        if (p == 0f) {
            edit(false)
            hideSheet()
            scroller.scrollTo(0, 0)
        }
    }

    private fun slide() {
        val x = -(1f - progress) * width * if (overlay.rtl) -1 else 1
        scroller.translationX = x
        addPill.translationX = x
        donePill.translationX = x
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        whole.set(0f, 0f, w.toFloat(), h.toFloat())
        WallpaperBackdrop.get(context).getBitmap(this, w, h, BLUR)
        slide()
    }

    override fun setInsets(i: Rect) {
        insets.set(i)
        val u = minOf(resources.displayMetrics.widthPixels.toFloat(), 520f * density) / SCREEN
        val top = maxOf(90f * u, i.top + 24f * density)
        column.setPadding(0, top.toInt(), 0, i.bottom + dp(28))
        (addPill.layoutParams as MarginLayoutParams).setMargins(dp(20), i.top + dp(4), dp(20), 0)
        (donePill.layoutParams as MarginLayoutParams).setMargins(dp(20), i.top + dp(4), dp(20), 0)
        soften()
        requestLayout()
    }

    private fun soften() {
        val more = if (grid.editing) 28f * density else 0f
        fade = (insets.top + 30f * density + more).toInt()
        shader.setFloatUniform("h", fade.toFloat())
        shader.setFloatUniform("bar", insets.top + more)
        shader.setFloatUniform("r", 7f * density)
        topNode.setRenderEffect(RenderEffect.createRuntimeShaderEffect(shader, "content"))
        scroller.invalidate()
        invalidate()
    }

    override fun onDraw(c: Canvas) {
        if (progress <= 0f) return
        val wall = WallpaperBackdrop.get(context).getBitmap(this, width, height, BLUR)
        if (wall != null) {
            paint.alpha = (progress * 255).toInt()
            c.drawBitmap(wall, null, whole, paint)
        }
        c.drawColor(((progress * if (wall != null) 0x52 else 0xB8).toInt() shl 24))
    }

    override fun drawChild(c: Canvas, child: View, time: Long): Boolean {
        if (child !== scroller || !c.isHardwareAccelerated || fade <= 0) return super.drawChild(c, child, time)
        node.setPosition(0, 0, width, height)
        val rec = node.beginRecording()
        val more = super.drawChild(rec, child, time)
        node.endRecording()
        topNode.setPosition(0, 0, width, fade)
        val top = topNode.beginRecording()
        top.drawRenderNode(node)
        topNode.endRecording()
        c.save()
        c.clipRect(0, fade, width, height)
        c.drawRenderNode(node)
        c.restore()
        c.drawRenderNode(topNode)
        return more
    }

    override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
        if (sheet != null) return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> begin(e)
            MotionEvent.ACTION_MOVE -> { speed?.addMovement(e); return follow(e) }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { removeCallbacks(longPress); closing = false }
        }
        return closing
    }

    override fun requestDisallowInterceptTouchEvent(no: Boolean) {
        if (no) removeCallbacks(longPress)
        super.requestDisallowInterceptTouchEvent(no)
    }

    private fun begin(e: MotionEvent) {
        downX = e.x
        downY = e.y
        speed?.recycle()
        speed = VelocityTracker.obtain().also { it.addMovement(e) }
        closing = progress < 1f
        if (closing) overlay.grab() else postDelayed(longPress, ViewConfiguration.getLongPressTimeout().toLong())
    }

    private fun follow(e: MotionEvent): Boolean {
        val dx = e.x - downX
        val dy = e.y - downY
        if (abs(dx) > slop || abs(dy) > slop) removeCallbacks(longPress)
        if (!closing && !grid.editing && abs(dx) > slop && abs(dx) > abs(dy) * 1.3f && (dx < 0) != overlay.rtl) {
            closing = true
            downX = e.x
            overlay.grab()
        }
        return closing
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        speed?.addMovement(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> return true
            MotionEvent.ACTION_MOVE -> if (closing || follow(e)) overlay.drag((e.x - downX) / width * if (overlay.rtl) -1 else 1)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(longPress)
                if (closing) {
                    speed?.computeCurrentVelocity(1000)
                    overlay.release((speed?.xVelocity ?: 0f) / width * if (overlay.rtl) -1 else 1)
                } else if (grid.editing && abs(e.x - downX) < slop && abs(e.y - downY) < slop) edit(false)
                closing = false
            }
        }
        return true
    }

    private fun held() {
        val at = IntArray(2)
        grid.getLocationInWindow(at)
        val x = downX - at[0]
        val y = downY - at[1]
        if (!grid.editing) {
            val now = android.os.SystemClock.uptimeMillis()
            val cancel = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, downX, downY, 0)
            grid.dispatchTouchEvent(cancel)
            cancel.recycle()
            edit(true)
        }
        scroller.adopt = true
        grid.grab(x, y)
    }

    private inner class Scroller : ScrollView(launcher) {
        var adopt = false
        private var onStack = false
        private var gridTouch = false

        init {
            isVerticalScrollBarEnabled = false
            clipChildren = false
            isFillViewport = true
        }

        override fun dispatchTouchEvent(e: MotionEvent): Boolean {
            if (e.actionMasked == MotionEvent.ACTION_DOWN) { adopt = false; gridTouch = false }
            if (adopt) {
                val copy = MotionEvent.obtain(e)
                copy.offsetLocation(-(column.left + grid.left).toFloat(), scrollY.toFloat() - grid.top - column.top)
                grid.onTouchEvent(copy)
                copy.recycle()
                if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) adopt = false
                return true
            }
            return super.dispatchTouchEvent(e)
        }

        override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
            if (e.actionMasked == MotionEvent.ACTION_DOWN) {
                val x = e.x
                val y = e.y + scrollY - grid.top
                onStack = !grid.editing && grid.tiles().any { it is StackTile && x > it.left && x < it.right && y > it.top && y < it.bottom }
            }
            return super.onInterceptTouchEvent(e) && !onStack
        }
    }

    val editing get() = grid.editing || sheet != null

    fun back(): Boolean {
        if (sheet != null) { hideSheet(); return true }
        if (grid.editing) { edit(false); return true }
        return false
    }

    fun edit(on: Boolean) {
        if (grid.editing == on) return
        grid.editing = on
        editPill.visibility = if (on) INVISIBLE else VISIBLE
        addPill.visibility = if (on) VISIBLE else GONE
        donePill.visibility = if (on) VISIBLE else GONE
        soften()
    }

    private fun save(order: List<View>) = TodayPrefs.save(launcher, order.mapNotNull { tiles[it] })

    private fun remove(v: View) {
        val item = tiles.remove(v) ?: return
        if (item.kind == TodayPrefs.WIDGET) host.deleteAppWidgetId(item.widgetId)
        grid.take(v)
        save(grid.tiles())
    }

    private fun add(item: TodayPrefs.Item) {
        val v = tile(item) ?: return
        tiles[v] = item
        grid.put(v, item.span, 0)
        save(grid.tiles())
        data.refresh(true)
        scroller.smoothScrollTo(0, 0)
        v.alpha = 0f
        v.animate().alpha(1f).setDuration(250).start()
    }

    private fun add(info: AppWidgetProviderInfo) {
        val id = host.allocateAppWidgetId()
        if (!widgets.bindAppWidgetIdIfAllowed(id, info.profile, info.provider, null)) {
            host.deleteAppWidgetId(id)
            Toast.makeText(launcher, R.string.today_add_failed, Toast.LENGTH_SHORT).show()
            return
        }
        add(TodayPrefs.Item(TodayPrefs.WIDGET, id, spanOf(info)))
        val optional = info.widgetFeatures and AppWidgetProviderInfo.WIDGET_FEATURE_CONFIGURATION_OPTIONAL != 0
        if (info.configure != null && !optional) {
            runCatching { host.startAppWidgetConfigureActivityForResult(launcher, id, 0, CONFIGURE, null) }
        }
    }

    private fun spanOf(info: AppWidgetProviderInfo): Span {
        val wide = if (info.targetCellWidth > 0) info.targetCellWidth else Math.round(info.minWidth / density / 80f)
        val tall = if (info.targetCellHeight > 0) info.targetCellHeight else Math.round(info.minHeight / density / 90f)
        return if (tall >= 3) Span.LARGE else if (wide >= 3) Span.MEDIUM else Span.SMALL
    }

    private fun showSheet() {
        if (sheet != null) return
        val list = LinearLayout(launcher).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(18), dp(16), insets.bottom + dp(16)) }
        val panel = ScrollView(launcher).apply {
            isVerticalScrollBarEnabled = false
            background = GradientDrawable().apply { setColor(0xF51C1C1E.toInt()); cornerRadii = FloatArray(8) { if (it < 4) 28 * density else 0f } }
            clipToOutline = true
            addView(list)
        }
        val cover = FrameLayout(launcher).apply {
            setBackgroundColor(0x66000000)
            setOnClickListener { hideSheet() }
            addView(panel, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT).apply { topMargin = insets.top + dp(60) })
        }
        fun title(s: String) = list.addView(TextView(launcher).apply {
            text = s
            setTextColor(0xFF98989D.toInt())
            textSize = 13f
            setPadding(dp(6), dp(14), dp(6), dp(6))
        })
        fun row(icon: android.graphics.drawable.Drawable?, name: String, under: String, tap: () -> Unit) {
            val words = LinearLayout(launcher).apply { orientation = LinearLayout.VERTICAL }
            words.addView(TextView(launcher).apply { text = name; setTextColor(0xFFFFFFFF.toInt()); textSize = 16f; maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
            words.addView(TextView(launcher).apply { text = under; setTextColor(0xFF98989D.toInt()); textSize = 13f; maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
            list.addView(LinearLayout(launcher).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(6), dp(8), dp(6), dp(8))
                if (icon != null) addView(ImageView(launcher).apply { setImageDrawable(icon) }, LinearLayout.LayoutParams(dp(38), dp(38)).apply { marginEnd = dp(14) })
                addView(words, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
                setOnClickListener { hideSheet(); tap() }
            })
        }
        val here = tiles.values.map { it.kind }.toSet()
        val missing = Kind.entries.filter { it.name !in here }
        if (missing.isNotEmpty()) {
            title(context.getString(R.string.today_own_widgets))
            missing.forEach { k -> row(null, context.getString(k.title), size(k.span)) { add(TodayPrefs.Item(k.name, span = k.span)) } }
        }
        title(context.getString(R.string.today_phone_widgets))
        addView(cover, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        sheet = cover
        panel.translationY = height.toFloat()
        cover.alpha = 0f
        cover.animate().alpha(1f).setDuration(200).start()
        panel.animate().translationY(0f).setDuration(380).setInterpolator(android.view.animation.PathInterpolator(0.2f, 0.9f, 0.2f, 1f)).start()
        THREAD_POOL_EXECUTOR.execute {
            val pm = launcher.packageManager
            val all = widgets.installedProviders.filter { it.widgetCategory and AppWidgetProviderInfo.WIDGET_CATEGORY_HOME_SCREEN != 0 && it.widgetFeatures and AppWidgetProviderInfo.WIDGET_FEATURE_HIDE_FROM_PICKER == 0 }
                .map { i ->
                    val a = runCatching { pm.getApplicationInfo(i.provider.packageName, 0) }.getOrNull()
                    Triple(i, i.loadLabel(pm).orEmpty(), a?.loadLabel(pm)?.toString() ?: i.provider.packageName) to a?.loadIcon(pm)
                }.sortedWith(compareBy({ it.first.third.lowercase() }, { it.first.second.lowercase() }))
            MAIN_EXECUTOR.execute {
                if (sheet === cover) all.forEach { (t, icon) -> row(icon, t.second, t.third + " · " + size(spanOf(t.first))) { add(t.first) } }
            }
        }
    }

    private fun size(s: Span) = context.getString(when (s) { Span.SMALL -> R.string.today_small; Span.MEDIUM -> R.string.today_medium; Span.LARGE -> R.string.today_large })

    private fun hideSheet() {
        val s = sheet ?: return
        sheet = null
        s.animate().alpha(0f).setDuration(180).withEndAction { removeView(s) }.start()
    }

    private fun open(vararg tries: Intent) {
        for (i in tries) {
            if (runCatching { launcher.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess) return
        }
        Toast.makeText(launcher, R.string.activity_not_found, Toast.LENGTH_SHORT).show()
    }

    private fun askCalendar() = launcher.requestPermissions(arrayOf(Manifest.permission.READ_CALENDAR), CONFIGURE)

    private fun web(url: String) = open(Intent(Intent.ACTION_VIEW, Uri.parse(url)))

    private fun go(to: Page) {
        when (to) {
            Page.STOCK -> data.stock?.let { web("https://finance.yahoo.com/quote/${Uri.encode(it)}") }
            Page.CALENDAR -> open(Intent(Intent.ACTION_VIEW, CalendarContract.CONTENT_URI.buildUpon().appendPath("time").appendPath("${System.currentTimeMillis()}").build()),
                Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_CALENDAR))
            Page.WEATHER -> open(if (data.weather == null) OmniJawsClient.get().settingsIntent else OmniJawsClient.get().getWeatherActivityIntent(launcher), OmniJawsClient.get().settingsIntent)
            Page.BATTERY -> open(Intent(Intent.ACTION_POWER_USAGE_SUMMARY))
            Page.BATTERIES ->
                if (launcher.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != android.content.pm.PackageManager.PERMISSION_GRANTED &&
                    !launcher.getSharedPreferences("today", 0).getBoolean("asked_bluetooth", false)) {
                    launcher.getSharedPreferences("today", 0).edit().putBoolean("asked_bluetooth", true).apply()
                    launcher.requestPermissions(arrayOf(Manifest.permission.BLUETOOTH_CONNECT), CONFIGURE)
                } else open(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
            Page.PHOTO -> data.memory?.let { open(Intent(Intent.ACTION_VIEW).setDataAndType(it.uri, "image/*").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) }
            Page.MUSIC -> data.song?.let { data.openApp(it.pkg) }
            Page.EDIT -> edit(true)
            Page.HOME_SETTINGS -> open(Intent(Intent.ACTION_APPLICATION_PREFERENCES).setPackage(launcher.packageName))
            Page.SYMBOLS -> askSymbols()
            Page.NEWS -> data.news?.let { web(it.link) }
            Page.STOCKS -> askSymbols()
            Page.SCREEN_TIME -> open(Intent(Settings.ACTION_APP_USAGE_SETTINGS), Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS), Intent(Settings.ACTION_SETTINGS))
        }
    }

    private fun askSymbols() {
        val field = EditText(launcher).apply { setText(TodayPrefs.symbols(launcher).joinToString(", ")); setSingleLine() }
        val around = FrameLayout(launcher).apply { setPadding(dp(22), dp(6), dp(22), 0); addView(field) }
        AlertDialog.Builder(launcher, android.R.style.Theme_DeviceDefault_Dialog_Alert).setTitle(R.string.today_stocks).setMessage(R.string.today_stocks_edit).setView(around)
            .setPositiveButton(android.R.string.ok) { _, _ -> TodayPrefs.setSymbols(launcher, field.text.toString()); data.refresh(true) }
            .setNegativeButton(android.R.string.cancel, null).show()
    }

    fun listen(on: Boolean) = runCatching { if (on) host.startListening() else host.stopListening() }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        removeCallbacks(longPress)
    }

    companion object {
        private const val HOST_ID = 1025
        private const val CONFIGURE = 0x7d1
        private const val BLUR = 60

        private const val TOP_FADE = """
            uniform shader content;
            uniform float h;
            uniform float bar;
            uniform float r;
            half4 main(float2 p) {
                float t = clamp(1.0 - (p.y - bar * 0.5) / (h - bar * 0.5), 0.0, 1.0);
                float rad = r * t;
                half4 sum = content.eval(p);
                float n = 1.0;
                if (rad > 0.4) {
                    for (int i = 1; i < 22; i++) {
                        float a = float(i) * 2.39996;
                        float d = sqrt(float(i) / 21.0) * rad;
                        sum += content.eval(p + float2(cos(a), sin(a)) * d);
                        n += 1.0;
                    }
                }
                return sum / half(n) * half(mix(1.0, 0.1, smoothstep(0.0, 0.8, t)));
            }
        """
    }
}

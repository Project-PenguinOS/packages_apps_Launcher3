/*
 * SPDX-FileCopyrightText: The PenguinOS Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.launcher3.today

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.text.format.DateFormat
import android.view.MotionEvent
import android.view.View
import com.android.launcher3.R
import com.android.launcher3.util.LiquidGlass
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Date
import java.util.Locale
import kotlin.math.cos
import kotlin.math.sin

enum class Span(val columns: Int, val width: Float, val height: Float) {
    SMALL(1, 164f, 164f),
    MEDIUM(2, 349f, 164f),
    LARGE(2, 349f, 363f),
}

const val SCREEN = 402f
const val RADIUS = 26f

enum class Kind(val title: Int, val span: Span, val byDefault: Boolean = true) {
    CALENDAR(R.string.today_calendar, Span.SMALL),
    WEATHER(R.string.today_weather, Span.SMALL),
    STACK(R.string.today_stack, Span.MEDIUM),
    TIPS(R.string.today_tips, Span.SMALL),
    BATTERY(R.string.today_battery, Span.SMALL),
    STOCKS(R.string.today_stocks, Span.MEDIUM),
    SCREEN(R.string.today_screen_time, Span.LARGE),
}

abstract class Card(context: Context, val span: Span, protected val data: TodayData) : View(context) {
    protected val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    protected val ink = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG)
    protected val box = RectF()
    private val outline = Path()
    private val rim = RectF()
    protected var unit = 1f

    init {
        isClickable = true
        setOnClickListener { tapped() }
    }

    abstract fun back(c: Canvas)
    abstract fun content(c: Canvas)
    open fun tapped() {}

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        unit = w / span.width
        rim.set(0f, 0f, w.toFloat(), h.toFloat())
        outline.reset()
        outline.addRoundRect(rim, RADIUS * unit, RADIUS * unit, Path.Direction.CW)
        paintSized()
    }

    open fun paintSized() {}

    override fun onDraw(c: Canvas) {
        val save = c.save()
        c.scale(unit, unit)
        back(c)
        paint.reset()
        paint.flags = Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG
        content(c)
        c.restoreToCount(save)
        LiquidGlass.lightIosRim(context, c, rim, RADIUS * unit, outline, 0.6f)
    }

    protected fun plate(c: Canvas, top: Int, bottom: Int, slant: Float = 0f) {
        paint.shader = LinearGradient(0f, 0f, span.width * slant, span.height, top, bottom, Shader.TileMode.CLAMP)
        box.set(0f, 0f, span.width, span.height)
        c.drawRoundRect(box, RADIUS, RADIUS, paint)
        paint.shader = null
    }

    protected fun face(size: Float, weight: Int, color: Int): TextPaint = ink.apply {
        reset()
        flags = Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG
        textSize = size
        typeface = faces.getOrPut(weight) { Typeface.create(Typeface.DEFAULT, weight, false) }
        this.color = color
    }

    protected fun Canvas.label(s: String, x: Float, y: Float, size: Float, weight: Int = 400, color: Int = WHITE, max: Float = span.width - x - 14f, align: Paint.Align = Paint.Align.LEFT): Float {
        val p = face(size, weight, color)
        p.textAlign = align
        val cut = TextUtils.ellipsize(s, p, max, TextUtils.TruncateAt.END).toString()
        drawText(cut, x, y, p)
        return p.measureText(cut)
    }

    protected fun Canvas.lines(s: CharSequence, x: Float, top: Float, width: Float, max: Int, p: TextPaint, spacing: Float) {
        val l = StaticLayout.Builder.obtain(s, 0, s.length, p, width.toInt()).setMaxLines(max).setEllipsize(TextUtils.TruncateAt.END)
            .setIncludePad(false).setLineSpacing(spacing - (p.fontMetrics.descent - p.fontMetrics.ascent), 1f).setAlignment(Layout.Alignment.ALIGN_NORMAL).build()
        save()
        translate(x, top)
        l.draw(this)
        restore()
    }

    protected fun picture(c: Canvas, b: Bitmap, to: RectF, radius: Float, up: Float = 0.5f) {
        val scale = maxOf(to.width() / b.width, to.height() / b.height)
        val m = Matrix()
        m.setScale(scale, scale)
        m.postTranslate(to.left + (to.width() - b.width * scale) / 2, to.top + (to.height() - b.height * scale) * up)
        paint.shader = BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply { setLocalMatrix(m) }
        c.drawRoundRect(to, radius, radius, paint)
        paint.shader = null
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> animate().scaleX(0.96f).scaleY(0.96f).setDuration(120).start()
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> animate().scaleX(1f).scaleY(1f).setDuration(220).start()
        }
        if (e.actionMasked == MotionEvent.ACTION_UP && tappedAt(e.x / unit, e.y / unit)) {
            isPressed = false
            return true
        }
        return super.onTouchEvent(e)
    }

    open fun tappedAt(x: Float, y: Float) = false

    protected fun ring(c: Canvas, cx: Float, cy: Float, r: Float, wide: Float, level: Int?) {
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = wide
        paint.color = 0x33FFFFFF
        c.drawCircle(cx, cy, r, paint)
        if (level != null) {
            paint.color = if (level <= 20) RED else GREEN
            paint.strokeCap = Paint.Cap.ROUND
            box.set(cx - r, cy - r, cx + r, cy + r)
            c.drawArc(box, -90f, 360f * level / 100f, false, paint)
            paint.strokeCap = Paint.Cap.BUTT
        }
        paint.style = Paint.Style.FILL
    }

    protected fun device(c: Canvas, kind: Int, cx: Float, cy: Float, charging: Boolean, r: Float = 29.2f) {
        if (charging) {
            val top = cy - r - 0.3f
            paint.color = GREEN
            path.reset()
            path.moveTo(cx + 2.2f, top - 8f); path.lineTo(cx - 4.6f, top + 1.4f); path.lineTo(cx - 0.4f, top + 1.4f)
            path.lineTo(cx - 2.2f, top + 8f); path.lineTo(cx + 4.6f, top - 1.4f); path.lineTo(cx + 0.4f, top - 1.4f)
            path.close()
            val halo = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 4f; color = 0xFF10101C.toInt(); strokeJoin = Paint.Join.ROUND }
            c.drawPath(path, halo)
            c.drawPath(path, paint)
        }
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1.6f
        paint.color = WHITE
        when (kind) {
            TodayData.PHONE -> {
                box.set(cx - 6.4f, cy - 11.6f, cx + 6.4f, cy + 11.6f)
                paint.style = Paint.Style.FILL
                paint.color = 0xFF55565C.toInt()
                c.drawRoundRect(box, 3f, 3f, paint)
                paint.style = Paint.Style.STROKE
                paint.color = WHITE
                c.drawRoundRect(box, 3f, 3f, paint)
                c.drawLine(cx - 1.6f, cy - 9.2f, cx + 1.6f, cy - 9.2f, paint)
            }
            TodayData.WATCH -> {
                box.set(cx - 7f, cy - 8f, cx + 7f, cy + 8f)
                c.drawRoundRect(box, 4f, 4f, paint)
                c.drawLine(cx - 4f, cy - 12f, cx + 4f, cy - 12f, paint)
                c.drawLine(cx - 4f, cy + 12f, cx + 4f, cy + 12f, paint)
            }
            TodayData.HEADPHONES -> {
                box.set(cx - 9f, cy - 10f, cx + 9f, cy + 8f)
                c.drawArc(box, 180f, 180f, false, paint)
                paint.style = Paint.Style.FILL
                box.set(cx - 10.5f, cy - 1f, cx - 5.5f, cy + 9f)
                c.drawRoundRect(box, 2f, 2f, paint)
                box.set(cx + 5.5f, cy - 1f, cx + 10.5f, cy + 9f)
                c.drawRoundRect(box, 2f, 2f, paint)
            }
            TodayData.BUDS -> {
                paint.style = Paint.Style.FILL
                for (side in intArrayOf(-1, 1)) {
                    c.save()
                    c.translate(cx + side * 6.2f, cy - 4f)
                    c.scale(side.toFloat(), 1f)
                    c.rotate(-14f)
                    box.set(-4.4f, -5.6f, 4.4f, 4.4f)
                    c.drawOval(box, paint)
                    box.set(0.6f, -1f, 4.2f, 13f)
                    c.drawRoundRect(box, 1.8f, 1.8f, paint)
                    c.restore()
                }
            }
            TodayData.CASE -> {
                box.set(cx - 11f, cy - 8.5f, cx + 11f, cy + 8.5f)
                c.drawRoundRect(box, 6.5f, 6.5f, paint)
                c.drawLine(cx - 11f, cy - 2f, cx + 11f, cy - 2f, paint)
                paint.style = Paint.Style.FILL
                c.drawCircle(cx, cy + 2.6f, 1.3f, paint)
            }
            else -> {
                paint.style = Paint.Style.FILL
                c.drawCircle(cx, cy, 5f, paint)
            }
        }
        paint.style = Paint.Style.FILL
    }

    companion object {
        const val WHITE = 0xFFFFFFFF.toInt()
        const val GREY = 0xFF8E8E93.toInt()
        const val RED = 0xFFFF453A.toInt()
        const val GREEN = 0xFF62D26A.toInt()
        private val faces = HashMap<Int, Typeface>()
        @JvmStatic protected val path = Path()
    }
}

class CalendarCard(context: Context, data: TodayData, private val ask: () -> Unit, private val go: (Page) -> Unit) : Card(context, Span.SMALL, data) {
    override fun back(c: Canvas) = plate(c, 0xFF1E1E1E.toInt(), 0xFF0A0A0A.toInt())

    override fun content(c: Canvas) {
        val day = LocalDate.now()
        c.label(day.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.getDefault()).uppercase(), 18f, 28f, 11.5f, 600, 0xFFE8503F.toInt())
        c.label("${day.dayOfMonth}", 17f, 61f, 34f, 300)
        val all = data.events
        if (all == null) {
            c.lines(context.getString(R.string.today_calendar_allow), 18f, 98f, 130f, 2, face(14.5f, 400, GREY), 18f)
            return
        }
        val now = System.currentTimeMillis()
        val next = all.filter { it.allDay || it.end > now }
        if (next.isEmpty()) {
            c.lines(context.getString(if (all.isEmpty()) R.string.today_no_events else R.string.today_no_more_events), 18f, 98f, 132f, 2, face(15f, 400, GREY), 18f)
            return
        }
        next.take(2).forEachIndexed { i, e ->
            val y = 78f + i * 38f
            paint.color = e.color
            box.set(18f, y, 21f, y + 31f)
            c.drawRoundRect(box, 1.5f, 1.5f, paint)
            c.label(e.title.ifEmpty { context.getString(R.string.today_event) }, 27f, y + 12f, 12.5f, 600)
            c.label(if (e.allDay) context.getString(R.string.today_all_day) else clock(e.begin) + " – " + clock(e.end), 27f, y + 27f, 11.5f, 400, 0xFFB0B0B5.toInt())
        }
    }

    private fun clock(t: Long) = DateFormat.getTimeFormat(context).format(Date(t))
    override fun tapped() = if (data.calendarAllowed) go(Page.CALENDAR) else ask()
}

class WeatherCard(context: Context, data: TodayData, private val go: (Page) -> Unit) : Card(context, Span.SMALL, data) {
    override fun back(c: Canvas) {
        val code = data.weather?.code ?: 32
        val hour = java.time.LocalTime.now().hour
        val night = hour < 6 || hour >= 19
        when {
            code in 1..12 || code in 37..40 || code in 45..47 || code == 35 -> plate(c, 0xFF3A4657.toInt(), 0xFF6D7B8D.toInt())
            code in 13..18 || code in 41..43 -> plate(c, 0xFF5C7391.toInt(), 0xFFA9BBCF.toInt())
            night -> plate(c, 0xFF0B1230.toInt(), 0xFF39466F.toInt())
            code in 19..28 -> plate(c, 0xFF4B6079.toInt(), 0xFF8FA1B5.toInt())
            else -> plate(c, 0xFF3B6496.toInt(), 0xFF8CA8CB.toInt())
        }
    }

    override fun content(c: Canvas) {
        val w = data.weather
        if (w == null) {
            c.label(context.getString(R.string.today_weather), 18f, 29f, 15f, 600)
            c.lines(context.getString(R.string.today_weather_setup), 18f, 92f, 130f, 3, face(14.5f, 500, WHITE), 19f)
            return
        }
        val wide = c.label(w.city, 18f, 29f, 15f, 600, max = 112f)
        arrow(c, 18f + wide + 4f, 18.5f)
        c.label("${w.temp}°", 17f, 71f, 46f, 300)
        if (w.code in 32..34 && w.code != 33) sun(c, 26.5f, 105f)
        else w.icon?.let {
            it.setBounds(15, 93, 39, 117)
            it.draw(c)
        }
        c.label(w.text, 18f, 129f, 13f, 600)
        if (w.high != null) c.label("H:${w.high}° L:${w.low}°", 18f, 146f, 13f, 600)
    }

    private fun arrow(c: Canvas, x: Float, y: Float) {
        paint.color = WHITE
        path.reset()
        path.moveTo(x + 10f, y); path.lineTo(x, y + 4.6f); path.lineTo(x + 4.6f, y + 5.4f); path.lineTo(x + 5.4f, y + 10f)
        path.close()
        c.drawPath(path, paint)
    }

    private fun sun(c: Canvas, cx: Float, cy: Float) {
        paint.color = 0xFFFFD43A.toInt()
        c.drawCircle(cx, cy, 4.2f, paint)
        paint.strokeWidth = 1.5f
        paint.strokeCap = Paint.Cap.ROUND
        for (i in 0 until 8) {
            val a = Math.PI * i / 4
            c.drawLine(cx + 6.3f * cos(a).toFloat(), cy + 6.3f * sin(a).toFloat(), cx + 8f * cos(a).toFloat(), cy + 8f * sin(a).toFloat(), paint)
        }
    }

    override fun tapped() = go(Page.WEATHER)
}

class BatteryCard(context: Context, data: TodayData, private val go: (Page) -> Unit) : Card(context, Span.SMALL, data) {
    override fun back(c: Canvas) = plate(c, 0x66060614, 0x66081030)

    override fun content(c: Canvas) {
        if (data.batteries.size > 1) {
            data.batteries.forEachIndexed { i, b ->
                val cx = 46f + 72f * (i % 2)
                val cy = 39f + 72f * (i / 2)
                ring(c, cx, cy, 23.5f, 5.4f, b.level)
                device(c, b.kind, cx, cy, b.charging, 23.5f)
                c.label("${b.level}%", cx, cy + 41f, 12.5f, 500, max = 60f, align = Paint.Align.CENTER)
            }
            return
        }
        val b = data.batteries.firstOrNull() ?: return
        ring(c, 44f, 44f, 29.2f, 6.6f, b.level)
        device(c, b.kind, 44f, 44f, b.charging)
        c.label("${b.level}%", 12f, 147f, 43f, 300)
    }

    override fun tapped() = go(Page.BATTERY)
}

class BatteriesCard(context: Context, data: TodayData, private val go: (Page) -> Unit) : Card(context, Span.MEDIUM, data) {
    override fun back(c: Canvas) = plate(c, 0x66060614, 0x66081030)

    override fun content(c: Canvas) {
        for (i in 0 until 4) {
            val cx = 51f + 82f * i
            val b = data.batteries.getOrNull(i)
            ring(c, cx, 64f, 29.2f, 6.6f, b?.level)
            if (b != null) {
                device(c, b.kind, cx, 64f, b.charging)
                c.label("${b.level}%", cx, 131f, 21.5f, 400, max = 78f, align = Paint.Align.CENTER)
            }
        }
    }

    override fun tapped() = go(Page.BATTERIES)
}

class MemoryCard(context: Context, data: TodayData, private val go: (Page) -> Unit) : Card(context, Span.MEDIUM, data) {
    override fun back(c: Canvas) = plate(c, 0xFF2A2A2C.toInt(), 0xFF1A1A1C.toInt())

    override fun content(c: Canvas) {
        val m = data.memory ?: return
        box.set(0f, 0f, span.width, span.height)
        picture(c, m.photo, box, RADIUS, 0.4f)
        paint.shader = LinearGradient(0f, 60f, 0f, 164f, 0, 0x80000000.toInt(), Shader.TileMode.CLAMP)
        c.drawRoundRect(box, RADIUS, RADIUS, paint)
        paint.shader = null
        c.label(context.getString(SEASONS[m.title]), 18f, 123f, 22f, 800, max = 260f)
        c.label("${m.year}", 18f, 143f, 12.5f, 700, 0xE6FFFFFF.toInt())
        paint.color = 0x73FFFFFF
        c.drawCircle(310f, 124f, 21.5f, paint)
        paint.color = WHITE
        triangle(c, 311.5f, 124f, 7.5f)
    }

    private fun triangle(c: Canvas, cx: Float, cy: Float, r: Float) {
        path.reset()
        path.moveTo(cx - r * 0.8f, cy - r); path.lineTo(cx + r, cy); path.lineTo(cx - r * 0.8f, cy + r)
        path.close()
        c.drawPath(path, paint)
    }

    override fun tapped() = go(Page.PHOTO)

    companion object {
        private val SEASONS = intArrayOf(R.string.today_winter, R.string.today_spring, R.string.today_summer, R.string.today_autumn)
    }
}

class MusicCard(context: Context, data: TodayData, private val go: (Page) -> Unit) : Card(context, Span.MEDIUM, data) {
    override fun back(c: Canvas) = plate(c, 0xFF3D3D3D.toInt(), 0xFF252525.toInt())

    override fun content(c: Canvas) {
        val s = data.song ?: return
        box.set(18f, 18f, 146f, 146f)
        if (s.cover != null) picture(c, s.cover, box, 5f)
        else {
            paint.color = 0xFF55555A.toInt()
            c.drawRoundRect(box, 5f, 5f, paint)
            note(c, 82f, 82f, 2.6f, 0xFFB5B5BA.toInt())
        }
        note(c, 320f, 30f, 1f, WHITE)
        c.label(context.getString(if (s.playing) R.string.today_now_playing else R.string.today_recently_played), 162f, 61f, 11f, 500, 0xFFB5B5BA.toInt())
        c.label(s.title, 162f, 81f, 16.5f, 600, max = 166f)
        c.label(s.artist, 162f, 101f, 16f, 400, 0xFFA8A8AD.toInt(), max = 166f)
        paint.color = 0x2EFFFFFF
        box.set(162f, 113f, 238f, 141f)
        c.drawRoundRect(box, 14f, 14f, paint)
        paint.color = WHITE
        if (s.playing) {
            c.drawRect(175f, 121.5f, 178.5f, 132.5f, paint)
            c.drawRect(181.5f, 121.5f, 185f, 132.5f, paint)
        } else {
            path.reset()
            path.moveTo(175f, 121.5f); path.lineTo(185f, 127f); path.lineTo(175f, 132.5f)
            path.close()
            c.drawPath(path, paint)
        }
        c.label(context.getString(if (s.playing) R.string.today_pause else R.string.today_play), 192f, 132.2f, 14.5f, 600, max = 46f)
    }

    private fun note(c: Canvas, cx: Float, cy: Float, k: Float, color: Int) {
        paint.color = color
        c.save()
        c.translate(cx, cy)
        c.scale(k, k)
        box.set(-9f, 5f, -2.6f, 10f); c.drawOval(box, paint)
        box.set(2.4f, 2.6f, 8.8f, 7.6f); c.drawOval(box, paint)
        path.reset()
        path.moveTo(-4.6f, 7.4f); path.lineTo(-4.6f, -6.4f); path.lineTo(8.8f, -9.4f); path.lineTo(8.8f, 5f)
        path.lineTo(6.8f, 5f); path.lineTo(6.8f, -4.6f); path.lineTo(-2.6f, -2.4f); path.lineTo(-2.6f, 7.4f)
        path.close()
        c.drawPath(path, paint)
        c.restore()
    }

    override fun tappedAt(x: Float, y: Float): Boolean {
        if (x !in 154f..250f || y !in 105f..150f) return false
        data.playOrPause()
        return true
    }

    override fun tapped() = go(Page.MUSIC)
}

class TipsCard(context: Context, data: TodayData, private val go: (Page) -> Unit) : Card(context, Span.SMALL, data) {
    private val tip get() = TIPS[Math.floorMod(LocalDate.now().toEpochDay(), TIPS.size.toLong()).toInt()]

    override fun back(c: Canvas) = plate(c, 0xFFF8D94E.toInt(), 0xFFF2B63F.toInt(), 0.9f)

    override fun content(c: Canvas) {
        val p = face(21f, 600, WHITE)
        p.shader = LinearGradient(0f, 18f, 0f, 52f, WHITE, 0xFFFFFF9C.toInt(), Shader.TileMode.CLAMP)
        c.lines(context.getString(tip.first), 18f, 17f, 134f, 5, p, 25.6f)
    }

    override fun tapped() = go(tip.second)

    companion object {
        private val TIPS = listOf(
            R.string.today_tip_edit to Page.EDIT,
            R.string.today_tip_stack to Page.EDIT,
            R.string.today_tip_library to Page.HOME_SETTINGS,
            R.string.today_tip_stocks to Page.SYMBOLS,
            R.string.today_tip_glass to Page.HOME_SETTINGS)
    }
}

class StocksCard(context: Context, data: TodayData, private val go: (Page) -> Unit) : Card(context, Span.MEDIUM, data) {
    private val dash = DashPathEffect(floatArrayOf(1.5f, 2f), 0f)

    override fun back(c: Canvas) = plate(c, 0xFF2A2A2B.toInt(), 0xFF0B0B0B.toInt())

    override fun content(c: Canvas) {
        c.label(context.getString(R.string.today_stocks), 18f, 27f, 15f, 600, max = 150f)
        val all = data.quotes
        if (all.isEmpty()) {
            if (data.quotesFailed) c.label(context.getString(R.string.today_stocks_none), 18f, 50f, 14f, 400, GREY)
        } else {
            val latest = all.maxOf { it.time }
            if (latest > 0) {
                val open = all.any { it.open }
                val today = DateFormat.format("yyyyMMdd", latest) == DateFormat.format("yyyyMMdd", System.currentTimeMillis())
                val at = if (today) DateFormat.getTimeFormat(context).format(Date(latest))
                    else DateFormat.format(DateFormat.getBestDateTimePattern(Locale.getDefault(), "EEEdMMM"), latest).toString()
                c.label(if (open) at else context.getString(R.string.today_stocks_closed, at), 331f, 26.5f, 11.5f, 500, GREY, max = 170f, align = Paint.Align.RIGHT)
            }
        }
        all.forEachIndexed { i, q -> row(c, q, if (i < ROWS) 18f else 183f, 37f + i % ROWS * 31.5f) }
        data.news?.let {
            paint.color = 0x1FFFFFFF
            c.drawRect(18f, 133f, 331f, 133.6f, paint)
            val wide = c.label(it.source, 18f, 150.5f, 12f, 600, GREY, max = 100f)
            c.label(it.title, 18f + wide + 7f, 150.5f, 12f, 600, max = 306f - wide)
        }
    }

    private fun row(c: Canvas, q: TodayData.Quote, x: Float, y: Float) {
        val percent = q.percent
        val rounded = percent?.let { Math.round(it * 100) }
        val color = if (rounded == null || rounded == 0L) GREY else if (rounded > 0) 0xFF43C759.toInt() else 0xFFFF5147.toInt()
        c.label(q.name, x, y + 12f, 12.2f, 600, max = 66f)
        c.label(q.market, x, y + 24.5f, 10.2f, 400, GREY, max = 66f)
        c.label(q.price, x + 148f, y + 12f, 12.2f, 600, max = 48f, align = Paint.Align.RIGHT)
        if (percent != null) c.label(String.format(Locale.getDefault(), "%+.2f%%", if (rounded == 0L) 0.0 else percent), x + 148f, y + 24.5f, 10.8f, 600, color, max = 48f, align = Paint.Align.RIGHT)
        if (q.prices.size > 1) line(c, q, x + 70f, y + 4f, 27f, 19f, color)
    }

    private fun line(c: Canvas, q: TodayData.Quote, left: Float, top: Float, wide: Float, tall: Float, color: Int) {
        val low = minOf(q.prices.min(), q.before)
        val range = (maxOf(q.prices.max(), q.before) - low).coerceAtLeast(q.before * 0.0005f)
        fun y(v: Float) = top + tall - (v - low) / range * tall
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 0.7f
        paint.color = 0x66FFFFFF
        paint.pathEffect = dash
        c.drawLine(left, y(q.before), left + wide, y(q.before), paint)
        paint.pathEffect = null
        path.reset()
        q.prices.forEachIndexed { i, v ->
            val x = left + q.times[i] * wide
            if (i == 0) path.moveTo(x, y(v)) else path.lineTo(x, y(v))
        }
        paint.strokeWidth = 1.3f
        paint.strokeJoin = Paint.Join.ROUND
        paint.strokeCap = Paint.Cap.ROUND
        paint.color = color
        c.drawPath(path, paint)
        paint.strokeCap = Paint.Cap.BUTT
        paint.style = Paint.Style.FILL
    }

    override fun tappedAt(x: Float, y: Float): Boolean {
        if (data.quotes.isEmpty() && data.news == null) return false
        if (y > 133f && data.news != null) go(Page.NEWS)
        else if (y < 35f) go(Page.STOCKS)
        else {
            val quote = data.quotes.getOrNull(((y - 37f) / 31.5f).toInt().coerceIn(0, ROWS - 1) + if (x < 175f) 0 else ROWS) ?: return false
            data.stock = quote.symbol
            go(Page.STOCK)
        }
        return true
    }

    override fun tapped() = if (data.quotes.isEmpty()) data.refresh(true) else go(Page.STOCKS)

    companion object {
        private const val ROWS = 3
    }
}

class ScreenCard(context: Context, data: TodayData, private val go: (Page) -> Unit) : Card(context, Span.LARGE, data) {
    private val dash = DashPathEffect(floatArrayOf(2f, 2f), 0f)

    override fun back(c: Canvas) = plate(c, 0xFF3B3B3D.toInt(), 0xFF2A2A2C.toInt())

    private fun time(ms: Long): String {
        val m = ms / 60_000
        return if (m >= 60) context.getString(R.string.today_hours_minutes, m / 60, m % 60) else context.getString(R.string.today_minutes, m)
    }

    override fun content(c: Canvas) {
        paint.color = 0xFF9A9AA0.toInt()
        c.drawCircle(32.5f, 34.5f, 14.5f, paint)
        paint.color = 0xFF4A4A4E.toInt()
        c.drawCircle(32.5f, 30.8f, 5f, paint)
        c.save()
        path.reset()
        path.addCircle(32.5f, 34.5f, 14.5f, Path.Direction.CW)
        c.clipPath(path)
        box.set(22.5f, 38f, 42.5f, 58f)
        c.drawOval(box, paint)
        c.restore()
        val s = data.screen
        c.label(if (s == null) "–" else time(s.total), 55f, 44f, 27.5f, 400)

        val left = 18f
        val right = 303f
        val top = 59f
        val bottom = 144f
        paint.color = 0x33FFFFFF
        paint.strokeWidth = 0.7f
        for (i in 0..2) c.drawLine(left, top + (bottom - top) * i / 2, right, top + (bottom - top) * i / 2, paint)
        c.label("60m", 307f, top + 4f, 11f, 400, 0xFF98989D.toInt(), max = 40f)
        c.label("30m", 307f, (top + bottom) / 2 + 4f, 11f, 400, 0xFF98989D.toInt(), max = 40f)
        c.label("0", 307f, bottom + 4f, 11f, 400, 0xFF98989D.toInt(), max = 40f)
        paint.style = Paint.Style.STROKE
        paint.pathEffect = dash
        for (i in 0..3) {
            val x = left + 71.3f * i
            c.drawLine(x, top, x, 161f, paint)
        }
        paint.pathEffect = null
        paint.style = Paint.Style.FILL
        val pattern = DateTimeFormatter.ofPattern(if (DateFormat.is24HourFormat(context)) "HH:mm" else "h a", Locale.getDefault())
        for (i in 0..3) c.label(java.time.LocalTime.of(i * 6, 0).format(pattern).uppercase(), left + 71.3f * i + 4f, 158.5f, 10.8f, 400, 0xFF98989D.toInt(), max = 66f)
        if (s == null) return

        s.hours.forEachIndexed { h, ms ->
            val x = left + 2.9f + h * 11.88f
            var y = bottom
            ms.forEachIndexed { i, v ->
                val tall = (v / 3_600_000f).coerceAtMost(1f) * (bottom - top)
                if (tall > 0.3f) {
                    paint.color = COLORS[i]
                    val up = (y - tall).coerceAtLeast(top)
                    c.drawRect(x, up, x + 6.5f, y, paint)
                    y = up
                }
            }
        }
        var x = 18f
        s.groups.forEachIndexed { i, (group, ms) ->
            val name = context.getString(GROUPS[group])
            val wide = c.label(name, x, 183f, 13f, 500, COLORS[i], max = 331f - x)
            c.label(time(ms), x, 199.5f, 13f, 400, 0xFFE8E8EA.toInt())
            x += maxOf(wide, 40f) + 29f
        }
        s.apps.forEachIndexed { i, a ->
            val ax = if (i % 2 == 0) 16f else 178.5f
            val ay = 226f + (i / 2) * 46f
            a.icon?.let {
                box.set(ax, ay, ax + 29f, ay + 29f)
                picture(c, it, box, 7.5f)
            }
            c.label(a.name, ax + 41f, ay + 12.5f, 12.8f, 500, max = 112f)
            c.label(time(a.ms), ax + 41f, ay + 27f, 12.3f, 400, 0xFF7C7C81.toInt(), max = 112f)
        }
    }

    override fun tapped() = go(Page.SCREEN_TIME)

    companion object {
        private val COLORS = intArrayOf(0xFF3478F6.toInt(), 0xFF5AC8CF.toInt(), 0xFFEF9A3D.toInt(), 0xFF5A5A5E.toInt())
        private val GROUPS = intArrayOf(R.string.today_group_productivity, R.string.today_group_social, R.string.today_group_utilities, R.string.today_group_games,
            R.string.today_group_entertainment, R.string.today_group_creativity, R.string.today_group_reading, R.string.today_group_travel)
    }
}

enum class Page { CALENDAR, WEATHER, BATTERY, BATTERIES, PHOTO, MUSIC, EDIT, HOME_SETTINGS, SYMBOLS, NEWS, STOCKS, STOCK, SCREEN_TIME }

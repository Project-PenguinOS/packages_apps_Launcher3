/*
 * SPDX-FileCopyrightText: The PenguinOS Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.launcher3.today

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Outline
import android.graphics.Paint
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import androidx.dynamicanimation.animation.FloatValueHolder
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin

class StackTile(context: Context, private val data: TodayData, private val cards: List<Pair<Card, () -> Boolean>>) : FrameLayout(context) {
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val holder = FloatValueHolder()
    private val spring = SpringAnimation(holder).setMinimumVisibleChange(0.002f)
        .setSpring(SpringForce().setStiffness(300f).setDampingRatio(0.86f))
    private val dots = Paint(Paint.ANTI_ALIAS_FLAG)
    private var shown: List<Card> = emptyList()
    private var at = 0f
    private var from = 0f
    private var downX = 0f
    private var downY = 0f
    private var speed: VelocityTracker? = null
    private var dotsAlpha = 0f
    private val hideDots = Runnable { fadeDots(0f) }

    init {
        setWillNotDraw(false)
        clipToOutline = true
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) =
                outline.setRoundRect(0, 0, view.width, view.height, RADIUS * view.width / Span.MEDIUM.width)
        }
        cards.forEach { addView(it.first, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)) }
        spring.addUpdateListener { _, v, _ -> at = v; place() }
        update()
    }

    fun update() {
        val now = cards.filter { it.second() }.map { it.first }
        if (now != shown) {
            val current = shown.getOrNull(index())
            shown = now
            spring.cancel()
            at = now.indexOf(current).coerceAtLeast(0).toFloat()
        }
        cards.forEach { it.first.invalidate() }
        place()
    }

    private fun index() = if (shown.isEmpty()) 0 else Math.floorMod(at.roundToInt(), shown.size)

    private fun place() {
        val n = shown.size
        cards.forEach { (card, _) ->
            val i = shown.indexOf(card)
            if (i < 0) { card.visibility = INVISIBLE; return@forEach }
            var off = (i - at) % n
            if (off > n / 2f) off -= n
            if (off < -n / 2f) off += n
            card.visibility = if (abs(off) < 1f || n == 1) VISIBLE else INVISIBLE
            card.translationY = off * height
            val small = 1f - 0.12f * abs(off).coerceAtMost(1f)
            card.scaleX = small
            card.scaleY = small
        }
        invalidate()
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        place()
    }

    private fun fadeDots(to: Float) {
        android.animation.ValueAnimator.ofFloat(dotsAlpha, to).setDuration(200).apply {
            addUpdateListener { dotsAlpha = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    override fun dispatchDraw(c: Canvas) {
        super.dispatchDraw(c)
        if (dotsAlpha <= 0f || shown.size < 2) return
        val u = width / Span.MEDIUM.width
        val top = height / 2f - (shown.size - 1) * 5f * u
        for (i in shown.indices) {
            dots.color = 0xFFFFFFFF.toInt()
            dots.alpha = ((if (i == index()) 1f else 0.4f) * dotsAlpha * 255).toInt()
            c.drawCircle(width - 8f * u, top + i * 10f * u, 2.6f * u, dots)
        }
    }

    override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downX = e.x; downY = e.y; speed?.recycle(); speed = VelocityTracker.obtain().also { it.addMovement(e) } }
            MotionEvent.ACTION_MOVE -> {
                speed?.addMovement(e)
                if (shown.size > 1 && abs(e.y - downY) > slop && abs(e.y - downY) > abs(e.x - downX)) {
                    parent.requestDisallowInterceptTouchEvent(true)
                    spring.cancel()
                    from = at
                    downY = e.y
                    removeCallbacks(hideDots)
                    fadeDots(1f)
                    return true
                }
            }
        }
        return false
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        speed?.addMovement(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_MOVE -> { at = from - ((e.y - downY) / height).coerceIn(-1f, 1f); place() }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                speed?.computeCurrentVelocity(1000)
                val v = -(speed?.yVelocity ?: 0f) / height.coerceAtLeast(1)
                speed?.recycle()
                speed = null
                val to = when {
                    v > 1.2f -> from.roundToInt() + 1
                    v < -1.2f -> from.roundToInt() - 1
                    else -> at.roundToInt()
                }
                holder.value = at
                spring.setStartVelocity(v)
                spring.animateToFinalPosition(to.toFloat())
                postDelayed(hideDots, 900)
            }
        }
        return true
    }
}

@SuppressLint("ViewConstructor")
class TodayGrid(context: Context, private val onMoved: (List<View>) -> Unit, private val onRemove: (View) -> Unit) : ViewGroup(context) {
    class Place(var span: Span) : LayoutParams(0, 0) {
        var x = 0
        var y = 0
        var set = false
    }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val badge = Paint(Paint.ANTI_ALIAS_FLAG)
    private var unit = 1f
    private var side = 0f
    private var held: View? = null
    private var grabX = 0f
    private var grabY = 0f
    private var tapped: View? = null
    private val order = ArrayList<View>()
    private val ease = PathInterpolator(0.2f, 0.9f, 0.3f, 1f)
    private val began = System.nanoTime()

    var editing = false
        set(value) {
            field = value
            if (!value) {
                drop()
                order.forEach { it.rotation = 0f }
            }
            invalidate()
        }

    init {
        clipChildren = false
        clipToPadding = false
        setWillNotDraw(false)
    }

    fun put(view: View, span: Span, index: Int = order.size) {
        order.add(index, view)
        addView(view, Place(span))
    }

    fun take(view: View) {
        order.remove(view)
        view.animate().scaleX(0.3f).scaleY(0.3f).alpha(0f).setDuration(200).withEndAction { removeView(view) }.start()
        requestLayout()
    }

    fun tiles(): List<View> = order

    override fun onMeasure(w: Int, h: Int) {
        val width = MeasureSpec.getSize(w)
        val wide = minOf(width.toFloat(), 520f * resources.displayMetrics.density)
        unit = wide / SCREEN
        side = (width - wide) / 2 + (SCREEN - Span.MEDIUM.width) / 2 * unit
        var y = 0f
        var hole = -1f
        val gap = GAP * unit
        order.forEach { v ->
            val p = v.layoutParams as Place
            val s = p.span
            val px: Float
            val py: Float
            if (s.columns == 1 && hole >= 0f) {
                px = side + (Span.SMALL.width + GAP) * unit
                py = hole
                hole = -1f
            } else {
                px = side
                py = y
                if (s.columns == 1) hole = y
                y += s.height * unit + gap
            }
            val nx = px.roundToInt()
            val ny = py.roundToInt()
            if (p.set && (p.x != nx || p.y != ny) && v !== held) {
                v.translationX += (p.x - nx).toFloat()
                v.translationY += (p.y - ny).toFloat()
                v.animate().translationX(0f).translationY(0f).setDuration(320).setInterpolator(ease).start()
            } else if (v === held) {
                v.translationX += (p.x - nx).toFloat()
                v.translationY += (p.y - ny).toFloat()
            }
            p.x = nx
            p.y = ny
            p.set = true
            v.measure(MeasureSpec.makeMeasureSpec((s.width * unit).roundToInt(), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec((s.height * unit).roundToInt(), MeasureSpec.EXACTLY))
        }
        for (i in 0 until childCount) {
            val v = getChildAt(i)
            if (v !in order) v.measure(MeasureSpec.makeMeasureSpec(v.width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(v.height, MeasureSpec.EXACTLY))
        }
        setMeasuredDimension(width, y.roundToInt())
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        for (i in 0 until childCount) {
            val v = getChildAt(i)
            val p = v.layoutParams as Place
            v.layout(p.x, p.y, p.x + v.measuredWidth, p.y + v.measuredHeight)
        }
    }

    override fun dispatchDraw(c: Canvas) {
        if (editing) {
            val t = (System.nanoTime() - began) / 1e9
            order.forEachIndexed { i, v -> v.rotation = if (v === held) 0f else (sin(t * 17 + i * 1.7) * if (v.height > v.width * 0.8f && v.width > 200 * unit) 0.35 else 0.8).toFloat() }
            postInvalidateOnAnimation()
        }
        super.dispatchDraw(c)
        if (!editing) return
        badge.color = 0xFF1C1C1E.toInt()
        badge.strokeWidth = 2f * unit
        badge.strokeCap = Paint.Cap.ROUND
        order.forEach { v ->
            if (v === held) return@forEach
            val x = v.left + v.translationX + 8f * unit
            val y = v.top + v.translationY + 8f * unit
            paint.color = 0xFFD9D9DE.toInt()
            c.drawCircle(x, y, 13f * unit, paint)
            c.drawLine(x - 5.5f * unit, y, x + 5.5f * unit, y, badge)
        }
    }

    override fun onInterceptTouchEvent(e: MotionEvent) = editing

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (!editing) return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                tapped = order.firstOrNull { abs(e.x - it.left - 8f * unit) < 24f * unit && abs(e.y - it.top - 8f * unit) < 24f * unit }
                grabX = e.x
                grabY = e.y
                return true
            }
            MotionEvent.ACTION_MOVE -> held?.let {
                it.translationX += e.x - grabX
                it.translationY += e.y - grabY
                grabX = e.x
                grabY = e.y
                reorder(it)
            }
            MotionEvent.ACTION_UP -> {
                tapped?.let { if (abs(e.x - grabX) < 12 * unit && abs(e.y - grabY) < 12 * unit) onRemove(it) }
                drop()
            }
            MotionEvent.ACTION_CANCEL -> drop()
        }
        return true
    }

    fun grab(x: Float, y: Float) {
        val v = order.firstOrNull { x >= it.left && x < it.right && y >= it.top && y < it.bottom } ?: return
        held = v
        tapped = null
        grabX = x
        grabY = y
        parent.requestDisallowInterceptTouchEvent(true)
        v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        v.elevation = 20f * unit
        v.animate().scaleX(1.05f).scaleY(1.05f).setDuration(160).start()
    }

    private fun reorder(v: View) {
        val cx = v.left + v.translationX + v.width / 2
        val cy = v.top + v.translationY + v.height / 2
        val over = order.firstOrNull { it !== v && cx > it.left && cx < it.right && cy > it.top && cy < it.bottom } ?: return
        val to = order.indexOf(over)
        order.remove(v)
        order.add(to, v)
        v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        requestLayout()
    }

    private fun drop() {
        val v = held ?: return
        held = null
        v.animate().translationX(0f).translationY(0f).scaleX(1f).scaleY(1f).setDuration(260).setInterpolator(ease).withEndAction { v.elevation = 0f }.start()
        onMoved(order)
    }

    companion object {
        const val GAP = 21f
    }
}

/*
 * SPDX-FileCopyrightText: The PenguinOS Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.launcher3.today

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.content.IntentFilter
import android.content.BroadcastReceiver
import android.content.Context
import android.content.SharedPreferences
import android.os.Bundle
import android.view.MotionEvent
import android.view.ViewGroup
import android.window.BackEvent
import androidx.dynamicanimation.animation.FloatValueHolder
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import com.android.launcher3.InsettableFrameLayout
import com.android.launcher3.Launcher
import com.android.launcher3.R
import com.android.launcher3.Utilities
import com.android.launcher3.util.BackPressHandler
import com.android.launcher3.util.SystemUiController
import com.android.systemui.plugins.shared.LauncherOverlayManager
import com.android.systemui.plugins.shared.LauncherOverlayManager.LauncherOverlayCallbacks
import com.android.systemui.plugins.shared.LauncherOverlayManager.LauncherOverlayTouchProxy
import java.io.PrintWriter

class TodayOverlay(private val launcher: Launcher) : LauncherOverlayManager, LauncherOverlayTouchProxy, BackPressHandler,
    SharedPreferences.OnSharedPreferenceChangeListener, Application.ActivityLifecycleCallbacks {

    val rtl = Utilities.isRtl(launcher.resources)
    private val page = TodayPage(launcher, this)
    private var callbacks: LauncherOverlayCallbacks? = null
    private var progress = 0f
    private var start = 0f
    private var lastAt = 0L
    private var lastProgress = 0f
    private var velocity = 0f
    private val holder = FloatValueHolder()
    private val spring = SpringAnimation(holder).setMinimumVisibleChange(0.001f)
        .setSpring(SpringForce().setStiffness(240f).setDampingRatio(1f))
    private val minute = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (progress > 0f) page.data.refresh()
        }
    }

    init {
        val root = launcher.findViewById<ViewGroup>(R.id.launcher)
        val drag = root.indexOfChild(launcher.dragLayer)
        root.addView(page, drag + 1, InsettableFrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        launcher.deviceProfile.insets?.let { page.setInsets(it) }
        spring.addUpdateListener { _, v, _ -> set(v.coerceIn(0f, 1f)) }
        launcher.setLauncherOverlay(this)
        launcher.sharedPrefs.registerOnSharedPreferenceChangeListener(this)
        launcher.registerActivityLifecycleCallbacks(this)
        launcher.registerReceiver(minute, IntentFilter(Intent.ACTION_TIME_TICK).apply { addAction(Intent.ACTION_BATTERY_CHANGED) }, Context.RECEIVER_NOT_EXPORTED)
        launcher.addBackAnimationCallback(this)
        if (launcher.isStarted) page.listen(true)
    }

    private fun set(p: Float) {
        if (p > 0f && progress == 0f) page.data.start()
        if (p == 0f && progress > 0f) page.data.stop()
        progress = p
        page.setProgress(p)
        launcher.systemUiController?.updateUiState(SystemUiController.UI_STATE_WIDGET_BOTTOM_SHEET,
            if (p > 0.5f) SystemUiController.FLAG_DARK_STATUS or SystemUiController.FLAG_DARK_NAV else 0)
        callbacks?.onOverlayScrollChanged(p)
    }

    fun grab() {
        spring.cancel()
        start = progress
    }

    fun drag(by: Float) = set((start + by).coerceIn(0f, 1f))

    fun release(v: Float) = settle(if (abs(v) > 0.6f) (if (v > 0) 1f else 0f) else if (progress > 0.5f) 1f else 0f, v)

    private fun abs(v: Float) = kotlin.math.abs(v)

    private fun settle(to: Float, v: Float) {
        if (progress == to) { set(to); return }
        holder.value = progress
        spring.setStartVelocity(v)
        spring.animateToFinalPosition(to)
    }

    override fun setOverlayCallbacks(c: LauncherOverlayCallbacks) {
        callbacks = c
    }

    override fun onFlingVelocity(velocity: Float) {}

    override fun onOverlayMotionEvent(ev: MotionEvent, scroll: Float) {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                grab()
                lastAt = ev.eventTime
                lastProgress = progress
                velocity = 0f
            }
            MotionEvent.ACTION_MOVE -> {
                set((start + scroll).coerceIn(0f, 1f))
                val dt = ev.eventTime - lastAt
                if (dt > 0) {
                    velocity = velocity * 0.4f + (progress - lastProgress) * 1000f / dt * 0.6f
                    lastAt = ev.eventTime
                    lastProgress = progress
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> release(velocity)
        }
    }

    override fun openOverlay() = settle(1f, 0f)

    override fun hideOverlay(animate: Boolean) {
        if (animate) settle(0f, 0f) else hideOverlay(0)
    }

    override fun hideOverlay(duration: Int) {
        if (duration > 0) settle(0f, 0f) else { spring.cancel(); if (progress > 0f) set(0f) }
    }

    override fun canHandleBack() = progress > 0f

    override fun onBackInvoked() {
        if (!page.back()) settle(0f, 0f)
    }

    override fun onBackProgressed(event: BackEvent) {}

    override fun onSharedPreferenceChanged(prefs: SharedPreferences, key: String?) {
        if (key == TodayPrefs.KEY) launcher.dragLayer.post { launcher.recreateOverlay() }
    }

    override fun onActivityDestroyed() {
        spring.cancel()
        if (progress > 0f) set(0f)
        page.data.stop()
        page.listen(false)
        (page.parent as? ViewGroup)?.removeView(page)
        launcher.setLauncherOverlay(null)
        launcher.sharedPrefs.unregisterOnSharedPreferenceChangeListener(this)
        launcher.unregisterActivityLifecycleCallbacks(this)
        launcher.unregisterReceiver(minute)
        launcher.removeBackAnimationCallback(this)
    }

    override fun onActivityStarted(activity: Activity) { page.listen(true) }
    override fun onActivityResumed(activity: Activity) { if (progress > 0f) { page.data.start(); page.data.refresh(true) } }
    override fun onActivityPaused(activity: Activity) {}
    override fun onActivityStopped(activity: Activity) { page.listen(false); page.data.stop() }
    override fun onActivityCreated(activity: Activity, state: Bundle?) {}
    override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) {}
    override fun onActivityDestroyed(activity: Activity) {}

    override fun dump(prefix: String, w: PrintWriter) {
        w.println("${prefix}TodayOverlay progress=$progress editing=${page.editing}")
    }
}

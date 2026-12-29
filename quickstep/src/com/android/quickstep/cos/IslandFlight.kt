/*
 * Copyright (C) 2026 The PenguinOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.quickstep.cos

import android.app.WindowConfiguration.WINDOWING_MODE_FULLSCREEN
import android.content.Context
import android.graphics.Rect
import android.graphics.RectF
import android.os.Bundle
import android.util.Size
import android.view.RemoteAnimationTarget
import com.android.launcher3.QuickstepTransitionManager
import com.android.launcher3.Utilities.boundToRange
import com.android.launcher3.anim.AnimatorListeners
import com.android.launcher3.uioverrides.QuickstepLauncher
import com.android.quickstep.SystemUiProxy
import com.android.quickstep.util.RectFSpringAnim
import java.lang.ref.WeakReference

/** Flies a closing app into its pill in the dynamic island instead of into its icon. */
class IslandFlight
private constructor(
    private val context: Context,
    private val packageName: String,
    private val windowSize: Size,
) {
    val targetRect = targetFor(bounds)
    private var spring: RectFSpringAnim? = null
    private var landed = false

    fun setAnimation(spring: RectFSpringAnim) {
        this.spring = spring
        spring.setCosMotion(RectFSpringAnim.CosMotion.ISLAND)
        spring.addAnimatorListener(AnimatorListeners.forEndCallback(Runnable { land() }))
        current = WeakReference(this)
        SystemUiProxy.INSTANCE.get(context).onIslandFlight(packageName, false)
    }

    fun getEndRadius(crop: RectF): Float = minOf(crop.width(), crop.height()) / 2f

    fun getWindowAlpha(progress: Float): Float {
        if (progress >= FADE_START) land()
        return boundToRange((FADE_END - progress) / (FADE_END - FADE_START), 0f, 1f)
    }

    /** The whole window, shrunk to a speck behind the middle of the pill. */
    private fun targetFor(pill: Rect): RectF {
        val halfWidth = pill.width() * TARGET_WIDTH / 2f
        val halfHeight = halfWidth * windowSize.height / windowSize.width
        val x = pill.exactCenterX()
        val y = pill.exactCenterY()
        return RectF(x - halfWidth, y - halfHeight, x + halfWidth, y + halfHeight)
    }

    private fun land() {
        if (landed) return
        landed = true
        SystemUiProxy.INSTANCE.get(context).onIslandFlight(packageName, true)
    }

    private fun retarget() {
        val target = targetFor(bounds)
        if (landed || targetRect == target) return
        targetRect.set(target)
        spring?.onTargetPositionChanged()
    }

    companion object {
        // Of the pill's width, as on iOS.
        private const val TARGET_WIDTH = 0.28f
        private const val FADE_START = 0.8f
        private const val FADE_END = 0.92f

        private const val KEY_PACKAGES = "packages"
        private const val KEY_BOUNDS = "bounds"

        private var packages = emptyList<String>()
        private var bounds = Rect()
        private var current: WeakReference<IslandFlight>? = null

        /** Takes the apps the island has something to show for, and where it shows them. */
        fun onTargetsChanged(targets: Bundle) {
            packages = targets.getStringArrayList(KEY_PACKAGES).orEmpty()
            bounds = targets.getParcelable(KEY_BOUNDS, Rect::class.java) ?: Rect()
            if (!bounds.isEmpty) current?.get()?.retarget()
        }

        /** The flight for this closing app, or null if it has no place in the island. */
        @JvmStatic
        fun create(launcher: QuickstepLauncher, app: RemoteAnimationTarget?): IslandFlight? {
            val packageName = app?.taskInfo?.topActivity?.packageName ?: return null
            val window = app.windowConfiguration
            val size = app.screenSpaceBounds
            if (
                packageName !in packages ||
                    bounds.isEmpty ||
                    size.isEmpty ||
                    app.isTranslucent ||
                    window.windowingMode != WINDOWING_MODE_FULLSCREEN ||
                    window.rotation != launcher.deviceProfile.deviceProperties.rotationHint ||
                    !QuickstepTransitionManager.cosExperience(launcher)
            ) {
                return null
            }
            return IslandFlight(launcher, packageName, Size(size.width(), size.height()))
        }
    }
}

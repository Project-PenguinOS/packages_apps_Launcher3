/*
 * Copyright (C) 2026 The PenguinOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.launcher3.util

import android.content.ContentResolver
import android.content.Context
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings

/** One immutable snapshot per settings change, shared by Launcher and Quickstep. */
class LauncherMotion private constructor(resolver: ContentResolver) {
    private val all = Settings.Secure.getInt(resolver, ALL, -1)
    @JvmField val apps = Settings.Secure.getInt(resolver, APPS, if (all == -1) 1 else all) == 1
    @JvmField val recents = Settings.Secure.getInt(resolver, RECENTS, all) == 1

    /** The sliders below scale the springs of the chosen preset. */
    @JvmField val ios = Settings.Secure.getInt(resolver, PRESET, 0) == PRESET_IOS

    private fun read(resolver: ContentResolver, name: String, min: Int, max: Int, default: Int) =
        Settings.Secure.getInt(resolver, PREFIX + name, default).coerceIn(min, max)

    @JvmField val openSpeed = read(resolver, "open_speed", 75, 150, 100)
    @JvmField val openStiffness = read(resolver, "open_stiffness", 70, 150, 100)
    @JvmField val openDamping = read(resolver, "open_damping", 96, 120, 104)
    @JvmField val closeSpeed = read(resolver, "close_speed", 80, 140, 100)
    @JvmField val closeDamping = read(resolver, "close_damping", 90, 115, 100)
    @JvmField val cornerSpeed = read(resolver, "corner_speed", 75, 150, 100)
    @JvmField val openFade = read(resolver, "open_fade", 5, 25, 10)
    @JvmField val closeFade = read(resolver, "close_fade", 55, 85, 70)
    @JvmField val recentsStiffness = read(resolver, "recents_stiffness", 70, 150, 100)
    @JvmField val folderStiffness = read(resolver, "folder_stiffness", 75, 150, 100)

    companion object {
        private const val ALL = "penguin_cos_experience"
        private const val APPS = "penguin_cos_app_motion"
        private const val RECENTS = "penguin_cos_recents"
        private const val PRESET = "penguin_cos_motion_preset"
        private const val PRESET_IOS = 1
        private const val PREFIX = "penguin_cos_motion_"
        @Volatile private var current: LauncherMotion? = null

        @JvmStatic
        fun get(context: Context): LauncherMotion = current ?: synchronized(this) {
            current ?: observe(context.applicationContext.contentResolver)
        }

        @JvmStatic
        fun recentsScale(): Double = (current?.recentsStiffness ?: 100) / 100.0

        private fun observe(resolver: ContentResolver): LauncherMotion {
            val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
                override fun onChange(selfChange: Boolean) {
                    current = LauncherMotion(resolver)
                }
            }
            val keys = listOf(
                ALL, APPS, RECENTS, PRESET,
                PREFIX + "open_speed",
                PREFIX + "open_stiffness",
                PREFIX + "open_damping",
                PREFIX + "close_speed",
                PREFIX + "close_damping",
                PREFIX + "corner_speed",
                PREFIX + "open_fade",
                PREFIX + "close_fade",
                PREFIX + "recents_stiffness",
                PREFIX + "folder_stiffness",
            )
            keys.forEach {
                resolver.registerContentObserver(Settings.Secure.getUriFor(it), false, observer)
            }
            return LauncherMotion(resolver).also { current = it }
        }
    }
}

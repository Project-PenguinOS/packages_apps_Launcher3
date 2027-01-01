/*
 * Copyright (C) 2026 The PenguinOS Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.quickstep.inputconsumers;

import android.content.Context;
import android.content.Intent;
import android.provider.Settings;

/** Holding the home pill brings SystemUI's camera ring card down to the thumb. */
final class CameraRingPill {

    static final int HOLD_MILLIS = 350;

    private static final String ACTION_SHOW_CARD =
            "com.penguin.systemui.action.SHOW_CAMERA_RING_CARD";

    private CameraRingPill() {}

    static boolean isEnabled(Context context) {
        return isOn(context, "status_bar_camera_ring", 0)
                && isOn(context, "status_bar_camera_ring_pill", 1);
    }

    static void showCard(Context context) {
        context.sendBroadcast(
                new Intent(ACTION_SHOW_CARD)
                        .setPackage("com.android.systemui")
                        .addFlags(Intent.FLAG_RECEIVER_REGISTERED_ONLY
                                | Intent.FLAG_RECEIVER_FOREGROUND));
    }

    private static boolean isOn(Context context, String key, int defaultValue) {
        return Settings.System.getInt(context.getContentResolver(), key, defaultValue) != 0;
    }
}

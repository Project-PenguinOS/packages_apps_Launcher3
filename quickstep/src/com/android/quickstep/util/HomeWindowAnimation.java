/*
 * Copyright (C) 2020 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.android.quickstep.util;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Matrix;
import android.graphics.Outline;
import android.graphics.Rect;
import android.graphics.RectF;
import android.view.RemoteAnimationTarget;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.widget.ImageView;

import androidx.annotation.Nullable;

import com.android.launcher3.DeviceProfile;
import com.android.launcher3.Utilities;

/** The window renderer and spring selection shared by swipe-home and predictive-back release. */
public final class HomeWindowAnimation implements RectFSpringAnim.OnUpdateListener,
        TransformParams.BuilderProxy {
    public interface Callbacks {
        float getWindowAlpha(float progress);
        default boolean isWidget() { return false; }
        default float getWindowCornerRadius(float progress) { return -1f; }
        void onUpdate(RectF rect, float progress, float visibleRadius);
    }

    private final RectF mSourceCrop;
    private final Rect mCrop = new Rect();
    private final Matrix mHomeToWindow;
    private final Matrix mMatrix = new Matrix();
    private final RectF mWindowRect = new RectF();
    private final RectF mWidgetCrop = new RectF();
    private final Matrix mInverse = new Matrix();
    private final RectF mStandInRect = new RectF();
    private final TransformParams mParams;
    private final float mStartRadius;
    private final float mEndRadius;
    private final RectFSpringAnim mSpring;
    private final Callbacks mCallbacks;
    // Draws the flight once the window itself is gone; see createStandIn().
    @Nullable
    private View mStandIn;
    private float mStandInRadius;
    // Which way is up for home in the window's own space, when the display has rotated.
    private final float[] mUp = {0f, -1f};
    private float mAlpha = 1f;

    public HomeWindowAnimation(RectF sourceCrop, Matrix homeToWindow, TransformParams params,
            float startRadius, float endRadius, RectFSpringAnim spring, Callbacks callbacks) {
        mSourceCrop = new RectF(sourceCrop);
        sourceCrop.roundOut(mCrop);
        mHomeToWindow = new Matrix(homeToWindow);
        mParams = params;
        mStartRadius = startRadius;
        mEndRadius = endRadius;
        mSpring = spring;
        homeToWindow.mapVectors(mUp);
        mCallbacks = callbacks;
    }

    /** The fallback destination is in Launcher coordinates, before the home-to-window map. */
    public static RectF defaultTargetRect(DeviceProfile dp) {
        Rect insets = dp.getDeviceProperties().getInsets();
        int halfIcon = dp.getWorkspaceProfile().getIconSizePx() / 2;
        float x = insets.left + dp.getDeviceProperties().getAvailableWidthPx() / 2f;
        int height = dp.getDeviceProperties().getAvailableHeightPx();
        float y = insets.top + Math.max(halfIcon, height - dp.getHotseatProfile().getBarSizePx());
        return new RectF(x - halfIcon, y - halfIcon, x + halfIcon, y + halfIcon);
    }

    public static RectFSpringAnim createSpring(Context context, DeviceProfile dp, RectF start,
            RectF target, boolean inHotseat, boolean widget) {
        boolean taskbarHotseat = dp.getDeviceProperties().getTaskbarConfiguration()
                .isTaskbarPresent() && inHotseat;
        return new RectFSpringAnim(taskbarHotseat
                ? new RectFSpringAnim.TaskbarHotseatSpringConfig(context, dp, start, target)
                : (widget ? new RectFSpringAnim.WidgetSpringConfig(context, dp, start, target)
                        : new RectFSpringAnim.DefaultSpringConfig(context, dp, start, target)));
    }

    @Override
    public void onUpdate(RectF currentRect, float progress) {
        float radius = Utilities.mapRange(progress, mStartRadius, mEndRadius);
        mHomeToWindow.mapRect(mWindowRect, currentRect);
        if (mCallbacks.isWidget()) {
            float scale;
            if (mSourceCrop.height() > mSourceCrop.width()) {
                scale = Math.min(mWindowRect.width() / mSourceCrop.width(), 1f);
                float croppedHeight = mSourceCrop.height() - mWindowRect.height() / scale;
                float translate = croppedHeight / 2;
                mWidgetCrop.set(0f, translate, mSourceCrop.width(),
                        mSourceCrop.height() - translate);
                mMatrix.setScale(scale, scale);
                mMatrix.postTranslate(mWindowRect.left,
                        mWindowRect.top - croppedHeight * scale / 2);
            } else {
                scale = Math.min(mWindowRect.height() / mSourceCrop.height(), 1f);
                float croppedWidth = mSourceCrop.width() - mWindowRect.width() / scale;
                float translate = croppedWidth / 2;
                mWidgetCrop.set(translate, 0f, mSourceCrop.width() - translate,
                        mSourceCrop.height());
                mMatrix.setScale(scale, scale);
                mMatrix.postTranslate(mWindowRect.left - croppedWidth * scale / 2,
                        mWindowRect.top);
            }
            mWidgetCrop.round(mCrop);
            float windowRadius = mCallbacks.getWindowCornerRadius(progress);
            if (windowRadius >= 0f) {
                mMatrix.invert(mInverse);
                radius = mInverse.mapRadius(windowRadius);
            }
        } else if (mSpring.isCos() && !mSourceCrop.isEmpty()) {
            radius = Utilities.mapRange(mSpring.getCosRadiusProgress(), mStartRadius, mEndRadius);
            cropToWindowRect();
        } else {
            mMatrix.setRectToRect(mSourceCrop, mWindowRect, Matrix.ScaleToFit.FILL);
        }
        mAlpha = mCallbacks.getWindowAlpha(progress);
        mParams.setTargetAlpha(mAlpha).setCornerRadius(radius);
        mParams.applySurfaceParams(mParams.createSurfaceParams(this));
        mStandInRadius = radius;
        updateStandIn();
        mCallbacks.onUpdate(currentRect, progress, mMatrix.mapRadius(radius));
    }

    /** Fills the rect with the window, scaled evenly and cut off at the end farthest from its top. */
    private void cropToWindowRect() {
        float scale = Math.max(mWindowRect.width() / mSourceCrop.width(),
                mWindowRect.height() / mSourceCrop.height());
        if (scale <= 0f) return;
        float width = Math.min(mWindowRect.width() / scale, mSourceCrop.width());
        float height = Math.min(mWindowRect.height() / scale, mSourceCrop.height());
        float left = mUp[0] > 0.5f ? mSourceCrop.right - width : mSourceCrop.left;
        float top = mUp[1] > 0.5f ? mSourceCrop.bottom - height : mSourceCrop.top;
        mCrop.set(Math.round(left), Math.round(top), Math.round(left + width),
                Math.round(top + height));
        mMatrix.setScale(scale, scale);
        mMatrix.postTranslate(mWindowRect.left - left * scale, mWindowRect.top - top * scale);
    }

    /** Returns a view showing [snapshot] that takes over this flight from the window. */
    @Nullable
    public View createStandIn(Context context, Bitmap snapshot) {
        if (mCallbacks.isWidget() || mSourceCrop.isEmpty()) {
            return null;
        }
        ImageView view = new ImageView(context);
        view.setImageBitmap(snapshot);
        view.setScaleType(ImageView.ScaleType.FIT_XY);
        view.setPivotX(0f);
        view.setPivotY(0f);
        view.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View v, Outline outline) {
                outline.setRoundRect(mCrop.left - Math.round(mSourceCrop.left),
                        mCrop.top - Math.round(mSourceCrop.top),
                        mCrop.right - Math.round(mSourceCrop.left),
                        mCrop.bottom - Math.round(mSourceCrop.top), mStandInRadius);
            }
        });
        view.setClipToOutline(true);
        mStandIn = view;
        // Where the window was last drawn, so the first frame does not show it full screen.
        updateStandIn();
        return view;
    }

    private void updateStandIn() {
        if (mStandIn == null) {
            return;
        }
        // Where the window surface transform puts the window.
        mMatrix.mapRect(mStandInRect, mSourceCrop);
        mStandIn.setScaleX(mStandInRect.width() / mSourceCrop.width());
        mStandIn.setScaleY(mStandInRect.height() / mSourceCrop.height());
        mStandIn.setTranslationX(mStandInRect.left);
        mStandIn.setTranslationY(mStandInRect.top);
        mStandIn.setAlpha(mAlpha);
        mStandIn.invalidateOutline();
    }

    /** Stops driving the stand-in; see createStandIn(). */
    public void clearStandIn() {
        mStandIn = null;
    }

    /** Size of the window content the stand-in shows, before the flight scales it. */
    public RectF getSourceCrop() {
        return mSourceCrop;
    }

    @Override
    public void onBuildTargetParams(SurfaceTransaction.SurfaceProperties builder,
            RemoteAnimationTarget app, TransformParams params) {
        builder.setMatrix(mMatrix).setWindowCrop(mCrop).setCornerRadius(params.getCornerRadius());
    }
}

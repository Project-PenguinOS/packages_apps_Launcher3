/*
 * Copyright (C) 2026 The PenguinOS Project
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

package com.android.quickstep;

import static android.app.WindowConfiguration.WINDOWING_MODE_FREEFORM;

import android.app.ActivityManager;
import android.app.ActivityOptions;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Outline;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.GradientDrawable;
import android.os.IBinder;
import android.os.RemoteException;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.SurfaceControl;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.window.IRemoteTransitionFinishedCallback;
import android.window.RemoteTransition;
import android.window.RemoteTransitionStub;
import android.window.TransitionInfo;

import android.animation.ValueAnimator;

import androidx.dynamicanimation.animation.DynamicAnimation;
import androidx.dynamicanimation.animation.SpringAnimation;
import androidx.dynamicanimation.animation.SpringForce;

import com.android.app.animation.Interpolators;
import com.android.launcher3.R;
import com.android.launcher3.util.Executors;
import com.android.launcher3.views.BaseDragLayer;
import com.android.systemui.shared.system.ActivityManagerWrapper;

public final class PenguinFloatTargets {

    public static final int NONE = 0;
    public static final int SPLIT = 1;
    public static final int FLOAT = 2;

    public static boolean isEnabled(Context context) {
        return Settings.Global.getInt(context.getContentResolver(),
                "penguin_floating_windows", 0) != 0;
    }

    public static Rect slotBounds(Context context, int displayWidth, int displayHeight,
            int topInset, int taskId) {
        final float density = context.getResources().getDisplayMetrics().density;
        final int margin = Math.round(10 * density);
        final int width = Math.round((displayWidth - 3 * margin) / 2f);
        final int height = Math.round(width * (float) displayHeight / displayWidth);
        boolean right = true;
        for (ActivityManager.RunningTaskInfo info
                : ActivityManagerWrapper.getInstance().getRunningTasks(false)) {
            if (info.taskId != taskId && info.isVisible
                    && info.getWindowingMode() == WINDOWING_MODE_FREEFORM) {
                right = info.configuration.windowConfiguration.getBounds().centerX()
                        <= displayWidth / 2;
            }
        }
        final int left = right ? displayWidth - margin - width : margin;
        final int top = topInset + margin;
        return new Rect(left, top, left + width, top + height);
    }

    public static void launch(int taskId, Rect bounds, Runnable onShown) {
        final ActivityOptions options = ActivityOptions.makeBasic();
        options.setLaunchWindowingMode(WINDOWING_MODE_FREEFORM);
        options.setLaunchBounds(bounds);
        options.setDisableStartingWindow(true);
        options.setRemoteTransition(new RemoteTransition(new Arrive(bounds, onShown),
                "PenguinFloatArrive"));
        if (!ActivityManagerWrapper.getInstance().startActivityFromRecents(taskId, options)) {
            onShown.run();
        }
    }

    public static View showStandIn(ViewGroup parent, Bitmap shot, Rect bounds, float radius) {
        final ImageView view = new ImageView(parent.getContext());
        view.setImageBitmap(shot);
        view.setScaleType(ImageView.ScaleType.FIT_XY);
        view.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View v, Outline outline) {
                outline.setRoundRect(0, 0, v.getWidth(), v.getHeight(), radius);
            }
        });
        view.setClipToOutline(true);
        final BaseDragLayer.LayoutParams lp =
                new BaseDragLayer.LayoutParams(bounds.width(), bounds.height());
        lp.customPosition = true;
        lp.x = bounds.left;
        lp.y = bounds.top;
        parent.addView(view, lp);
        return view;
    }

    private static final class Arrive extends RemoteTransitionStub {
        private final Rect mFrom;
        private final Runnable mOnShown;

        Arrive(Rect from, Runnable onShown) {
            mFrom = new Rect(from);
            mOnShown = onShown;
        }

        @Override
        public void startAnimation(IBinder transition, TransitionInfo info,
                SurfaceControl.Transaction t, IRemoteTransitionFinishedCallback finishCallback) {
            SurfaceControl leash = null;
            Rect end = null;
            float endX = 0;
            float endY = 0;
            for (TransitionInfo.Change change : info.getChanges()) {
                t.show(change.getLeash());
                if (change.getSnapshot() != null) {
                    t.hide(change.getSnapshot());
                }
                if (change.getTaskInfo() != null && change.getTaskInfo().getWindowingMode()
                        == WINDOWING_MODE_FREEFORM && leash == null) {
                    leash = change.getLeash();
                    end = change.getEndAbsBounds();
                    endX = change.getEndRelOffset().x;
                    endY = change.getEndRelOffset().y;
                    t.setAlpha(leash, 1f);
                }
            }
            final SurfaceControl target = leash;
            final Rect to = end;
            final float toX = endX;
            final float toY = endY;
            if (target == null || to.isEmpty() || to.equals(mFrom)) {
                t.apply();
                finish(finishCallback, null);
                return;
            }
            final float scale = (float) mFrom.width() / to.width();
            t.setMatrix(target, scale, 0, 0, scale);
            t.setPosition(target, toX + mFrom.left - to.left, toY + mFrom.top - to.top);
            t.apply();
            Executors.MAIN_EXECUTOR.execute(() -> {
                final ValueAnimator anim = ValueAnimator.ofFloat(0f, 1f);
                anim.setDuration(320);
                anim.setInterpolator(Interpolators.EMPHASIZED_DECELERATE);
                anim.addUpdateListener(a -> {
                    final float f = (float) a.getAnimatedValue();
                    final float s = scale + (1f - scale) * f;
                    final SurfaceControl.Transaction step = new SurfaceControl.Transaction();
                    step.setMatrix(target, s, 0, 0, s);
                    step.setPosition(target, toX + (mFrom.left - to.left) * (1f - f),
                            toY + (mFrom.top - to.top) * (1f - f));
                    step.apply();
                });
                anim.addListener(new android.animation.AnimatorListenerAdapter() {
                    @Override
                    public void onAnimationEnd(android.animation.Animator animation) {
                        final SurfaceControl.Transaction done = new SurfaceControl.Transaction();
                        done.setMatrix(target, 1, 0, 0, 1);
                        done.setPosition(target, toX, toY);
                        finish(finishCallback, done);
                    }
                });
                anim.start();
            });
        }

        private void finish(IRemoteTransitionFinishedCallback callback,
                SurfaceControl.Transaction t) {
            Executors.MAIN_EXECUTOR.getHandler().postDelayed(mOnShown, 120);
            try {
                callback.onTransitionFinished(null, t);
            } catch (RemoteException e) {
            }
        }
    }

    private final Context mContext;
    private final ViewGroup mParent;
    private final float mDensity;
    private final FrameLayout mRoot;
    private final LinearLayout mSplit;
    private final LinearLayout mFloat;
    private final TextView mFloatLabel;
    private final int mCardHeight;
    private final int mCardExpanded;
    private int mTarget = NONE;

    public PenguinFloatTargets(ViewGroup parent, int topInset) {
        mParent = parent;
        mContext = parent.getContext();
        mDensity = mContext.getResources().getDisplayMetrics().density;
        mCardHeight = dp(66);
        mCardExpanded = dp(124);

        mRoot = new FrameLayout(mContext);
        mRoot.setClipChildren(false);
        final int margin = dp(12);
        final int width = parent.getWidth() > 0 ? parent.getWidth()
                : mContext.getResources().getDisplayMetrics().widthPixels;
        final int cardWidth = Math.round((width - 3 * margin) / 2f);

        mSplit = makeCard(R.drawable.penguin_float_target_split,
                mContext.getString(R.string.penguin_float_target_split));
        mFloat = makeCard(R.drawable.penguin_float_target_float,
                mContext.getString(R.string.penguin_float_target_float));
        mFloatLabel = (TextView) mFloat.getChildAt(1);

        final FrameLayout.LayoutParams slp = new FrameLayout.LayoutParams(cardWidth, mCardHeight);
        slp.leftMargin = margin;
        slp.topMargin = topInset + dp(8);
        mRoot.addView(mSplit, slp);
        final FrameLayout.LayoutParams flp = new FrameLayout.LayoutParams(cardWidth, mCardHeight);
        flp.leftMargin = margin * 2 + cardWidth;
        flp.topMargin = topInset + dp(8);
        mRoot.addView(mFloat, flp);
    }

    private int dp(float v) {
        return Math.round(v * mDensity);
    }

    private LinearLayout makeCard(int icon, String label) {
        final LinearLayout card = new LinearLayout(mContext);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setGravity(Gravity.CENTER);
        final GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(20));
        bg.setColor(0x8CF2F2F7);
        card.setBackground(bg);
        card.setPadding(dp(10), dp(6), dp(10), dp(6));

        final ImageView iv = new ImageView(mContext);
        iv.setImageResource(icon);
        iv.setImageTintList(ColorStateList.valueOf(0xFF2C2C2E));
        card.addView(iv, new LinearLayout.LayoutParams(dp(20), dp(20)));

        final TextView tv = new TextView(mContext);
        tv.setText(label);
        tv.setTextColor(0xFF2C2C2E);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tv.setGravity(Gravity.CENTER);
        final LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.topMargin = dp(4);
        card.addView(tv, tlp);
        return card;
    }

    public void show() {
        mParent.addView(mRoot, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        for (View card : new View[] {mSplit, mFloat}) {
            card.setTranslationY(-dp(36));
            card.setAlpha(0f);
            spring(card, DynamicAnimation.TRANSLATION_Y, 0f);
            card.animate().alpha(1f).setDuration(220).start();
        }
    }

    public int update(float x, float y) {
        final float width = mParent.getWidth();
        int target = NONE;
        if (y < mParent.getHeight() * (mTarget == NONE ? 0.6f : 0.68f)) {
            if (x < width * (mTarget == SPLIT ? 0.45f : 0.38f)) {
                target = SPLIT;
            } else if (x > width * (mTarget == FLOAT ? 0.55f : 0.62f)) {
                target = FLOAT;
            }
        }
        if (target == mTarget) return mTarget;
        mTarget = target;
        if (target != NONE) {
            mRoot.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
        }
        SystemUiProxy.INSTANCE.get(mContext).setFloatingTasksHidden(target != NONE);
        setHot(mSplit, target == SPLIT);
        setHot(mFloat, target == FLOAT);
        mFloatLabel.setText(target == FLOAT ? R.string.penguin_float_target_release
                : R.string.penguin_float_target_float);
        final ViewGroup.LayoutParams lp = mFloat.getLayoutParams();
        lp.height = target == FLOAT ? mCardExpanded : mCardHeight;
        mFloat.setGravity(target == FLOAT ? Gravity.TOP | Gravity.CENTER_HORIZONTAL
                : Gravity.CENTER);
        mFloat.setPadding(dp(10), target == FLOAT ? dp(14) : dp(6), dp(10), dp(6));
        mFloat.setLayoutParams(lp);
        mSplit.animate().alpha(target == FLOAT ? 0f : 1f).setDuration(140).start();
        return mTarget;
    }

    private void setHot(View card, boolean hot) {
        ((GradientDrawable) card.getBackground()).setColor(hot ? 0xD9FFFFFF : 0x8CF2F2F7);
        card.setScaleX(0.94f);
        card.setScaleY(0.94f);
        spring(card, DynamicAnimation.SCALE_X, 1f);
        spring(card, DynamicAnimation.SCALE_Y, 1f);
    }

    public int getTarget() {
        return mTarget;
    }

    public void hide() {
        SystemUiProxy.INSTANCE.get(mContext).setFloatingTasksHidden(false);
        final View root = mRoot;
        root.animate().alpha(0f).setDuration(150).withEndAction(() -> {
            if (root.getParent() == mParent) mParent.removeView(root);
        }).start();
    }

    private static void spring(View v, DynamicAnimation.ViewProperty property, float to) {
        final SpringAnimation anim = new SpringAnimation(v, property, to);
        anim.getSpring().setDampingRatio(0.75f).setStiffness(SpringForce.STIFFNESS_MEDIUM);
        anim.start();
    }

    public static RectF toRectF(Rect r) {
        return new RectF(r);
    }
}

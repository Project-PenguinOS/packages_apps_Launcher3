/*
 * Copyright (C) 2019 The Android Open Source Project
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


import static java.lang.annotation.RetentionPolicy.SOURCE;

import android.animation.Animator;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.PointF;
import android.graphics.Rect;
import android.graphics.RectF;
import android.view.Choreographer;

import androidx.annotation.IntDef;
import androidx.annotation.Nullable;
import androidx.dynamicanimation.animation.DynamicAnimation.OnAnimationEndListener;
import androidx.dynamicanimation.animation.FloatPropertyCompat;
import androidx.dynamicanimation.animation.SpringAnimation;
import androidx.dynamicanimation.animation.SpringForce;

import com.android.launcher3.DeviceProfile;
import com.android.launcher3.QuickstepTransitionManager;
import com.android.launcher3.R;
import com.android.launcher3.Utilities;
import com.android.launcher3.util.DynamicResource;
import com.android.launcher3.util.LauncherMotion;
import com.android.quickstep.SurfaceReleaseCheck;
import com.android.systemui.plugins.ResourceProvider;

import java.lang.annotation.Retention;
import java.util.ArrayList;
import java.util.List;


/**
 * Applies spring forces to animate from a starting rect to a target rect,
 * while providing update callbacks to the caller.
 */
public class RectFSpringAnim extends SurfaceReleaseCheck {

    private static final FloatPropertyCompat<RectFSpringAnim> RECT_CENTER_X =
            new FloatPropertyCompat<RectFSpringAnim>("rectCenterXSpring") {
                @Override
                public float getValue(RectFSpringAnim anim) {
                    return anim.mCurrentCenterX;
                }

                @Override
                public void setValue(RectFSpringAnim anim, float currentCenterX) {
                    anim.mCurrentCenterX = currentCenterX;
                    anim.onUpdate();
                }
            };

    private static final FloatPropertyCompat<RectFSpringAnim> RECT_Y =
            new FloatPropertyCompat<RectFSpringAnim>("rectYSpring") {
                @Override
                public float getValue(RectFSpringAnim anim) {
                    return anim.mCurrentY;
                }

                @Override
                public void setValue(RectFSpringAnim anim, float y) {
                    anim.mCurrentY = y;
                    anim.onUpdate();
                }
            };

    private static final FloatPropertyCompat<RectFSpringAnim> RECT_SCALE_PROGRESS =
            new FloatPropertyCompat<RectFSpringAnim>("rectScaleProgress") {
                @Override
                public float getValue(RectFSpringAnim object) {
                    return object.mCurrentScaleProgress;
                }

                @Override
                public void setValue(RectFSpringAnim object, float value) {
                    object.mCurrentScaleProgress = value;
                    object.onUpdate();
                }
            };

    private final RectF mStartRect;
    private final RectF mTargetRect;
    private final RectF mCurrentRect = new RectF();
    private final List<OnUpdateListener> mOnUpdateListeners = new ArrayList<>();
    private final List<Animator.AnimatorListener> mAnimatorListeners = new ArrayList<>();

    private float mCurrentCenterX;
    private float mCurrentY;
    // If true, tracking the bottom of the rects, else tracking the top.
    private float mCurrentScaleProgress;
    private SpringAnimation mRectXSpring;
    private SpringAnimation mRectYSpring;
    private SpringAnimation mRectScaleAnim;
    private boolean mAnimsStarted;
    private boolean mPaused;
    private boolean mRectXAnimEnded;
    private boolean mRectYAnimEnded;
    private boolean mRectScaleAnimEnded;

    /**
     * Indicates which part of the start & target rects we are interpolating between.
     */
    public static final int TRACKING_TOP = 0;
    public static final int TRACKING_CENTER = 1;
    public static final int TRACKING_BOTTOM = 2;

    @Retention(SOURCE)
    @IntDef(value = {TRACKING_TOP,
                    TRACKING_CENTER,
                    TRACKING_BOTTOM})
    public @interface Tracking{}

    @Tracking
    public final int mTracking;
    protected final float mStiffnessX;
    protected final float mStiffnessY;
    protected final float mDampingX;
    protected final float mDampingY;
    protected final float mRectStiffness;
    private final boolean mCos;
    // How far down its height the rect is held in place: 0 at the top, 0.5 in the middle.
    private float mCosAnchor;
    private CosMotion mCosMotion = CosMotion.SWIPE_HOME;
    private CosSpring[] mCosSprings;
    private float mCosRadiusProgress;
    private float mCosFadeEnd = 0.7f;
    private float mCosFadeLength = 0.3f;
    private long mCosLastFrameNanos;
    private final Choreographer.FrameCallback mCosFrame = this::onCosFrame;

    public RectFSpringAnim(SpringConfig config) {
        mStartRect = config.startRect;
        mTargetRect = config.targetRect;
        mCurrentCenterX = mStartRect.centerX();

        setCanRelease(true);

        mTracking = config.tracking;
        mStiffnessX = config.stiffnessX;
        mStiffnessY = config.stiffnessY;
        mDampingX = config.dampingX;
        mDampingY = config.dampingY;
        mRectStiffness = config.rectStiffness;
        mCos = config.cos;
        mCosAnchor = config.cosAnchor;

        mCurrentY = getTrackedYFromRect(mStartRect);
    }

    public RectF getTargetRect() {
        return mTargetRect;
    }

    private float getTrackedYFromRect(RectF rect) {
        if (mCos) {
            return rect.top + mCosAnchor * rect.height();
        }
        switch (mTracking) {
            case TRACKING_TOP:
                return rect.top;
            case TRACKING_BOTTOM:
                return rect.bottom;
            case TRACKING_CENTER:
            default:
                return rect.centerY();
        }
    }

    public void onTargetPositionChanged() {
        if (isEnded() || mPaused) {
            return;
        }

        if (mCos) {
            if (mCosSprings != null) {
                setCosTargets();
            }
            return;
        }

        if (mRectXSpring != null) {
            mRectXSpring.animateToFinalPosition(mTargetRect.centerX());
            mRectXAnimEnded = false;
        }

        if (mRectYSpring != null) {
            switch (mTracking) {
                case TRACKING_TOP:
                    mRectYSpring.animateToFinalPosition(mTargetRect.top);
                    break;
                case TRACKING_BOTTOM:
                    mRectYSpring.animateToFinalPosition(mTargetRect.bottom);
                    break;
                case TRACKING_CENTER:
                    mRectYSpring.animateToFinalPosition(mTargetRect.centerY());
                    break;
            }
            mRectYAnimEnded = false;
        }
    }

    public void addOnUpdateListener(OnUpdateListener onUpdateListener) {
        mOnUpdateListeners.add(onUpdateListener);
    }

    public void addAnimatorListener(Animator.AnimatorListener animatorListener) {
        mAnimatorListeners.add(animatorListener);
    }

    /**
     * Starts the fling/spring animation.
     * @param context The activity context.
     * @param velocityPxPerMs Velocity of swipe in px/ms.
     */
    public void start(Context context, @Nullable DeviceProfile profile, PointF velocityPxPerMs) {
        startSprings(context, velocityPxPerMs);
        for (Animator.AnimatorListener animatorListener : mAnimatorListeners) {
            animatorListener.onAnimationStart(null);
        }
    }

    /**
     * Holds the rect where it is, without ending the animation, so it can follow a finger.
     */
    public void pause() {
        if (!mAnimsStarted || mPaused || isEnded()) {
            return;
        }
        mPaused = true;
        if (mCos) {
            Choreographer.getInstance().removeFrameCallback(mCosFrame);
            return;
        }
        mRectXSpring.cancel();
        mRectYSpring.cancel();
        mRectScaleAnim.cancel();
    }

    /**
     * Moves a paused rect by the given offset. Dragging down grows it back towards its start size.
     */
    public void dragBy(float dx, float dy) {
        if (!mPaused) {
            return;
        }
        mCurrentCenterX += dx;
        mCurrentY += dy;
        mCurrentScaleProgress = Utilities.boundToRange(
                mCurrentScaleProgress - dy / mStartRect.height(), 0f, 1f);
        if (mCos) {
            mCosSprings[COS_SIZE].value = Utilities.mapRange(mCurrentScaleProgress,
                    cosSize(mStartRect), cosSize(mTargetRect));
            mCosSprings[COS_RATIO].value = Utilities.mapRange(mCurrentScaleProgress,
                    cosRatio(mStartRect), cosRatio(mTargetRect));
        }
        onUpdate();
    }

    /**
     * Springs a paused rect on to its target, starting at the given velocity.
     */
    public void resume(Context context, PointF velocityPxPerMs) {
        if (!mPaused) {
            return;
        }
        mPaused = false;
        mRectXAnimEnded = false;
        mRectYAnimEnded = false;
        mRectScaleAnimEnded = false;
        startSprings(context, velocityPxPerMs);
    }

    public boolean isRunning() {
        return mAnimsStarted && !isEnded();
    }

    /** Picks the springs of a flight with OxygenOS motion. Call before it starts. */
    public void setCosMotion(CosMotion motion) {
        mCosMotion = motion;
        if (motion == CosMotion.ISLAND) {
            mCosAnchor = 0.5f;
        }
        mCurrentY = getTrackedYFromRect(mStartRect);
    }

    /** Opacity of the window over its icon, which stays opaque underneath. */
    public float getCosWindowAlpha() {
        return Utilities.boundToRange((mCosFadeEnd - mCurrentScaleProgress) / mCosFadeLength, 0f, 1f);
    }

    /** The corners round on a spring of their own; see {@link #getCosRadius}. */
    public float getCosRadiusProgress() {
        return mCosRadiusProgress;
    }

    /**
     * On-screen corner radius of the current rect, given those of the start and target rects. The
     * corners change in proportion to the window, not on screen.
     */
    public float getCosRadius(float startRadius, float targetRadius) {
        return mCurrentRect.width() * Utilities.mapRange(mCosRadiusProgress,
                startRadius / Math.max(1f, mStartRect.width()),
                targetRadius / Math.max(1f, mTargetRect.width()));
    }

    public boolean isCos() {
        return mCos;
    }

    public boolean isIslandFlight() {
        return mCos && mCosMotion == CosMotion.ISLAND;
    }

    public RectF getCurrentRect() {
        return mCurrentRect;
    }

    /** Whether a cos flight animates the width, and takes the height from the shape. */
    private boolean isCosWidthDriven() {
        return mStartRect.height() >= mStartRect.width();
    }

    private float cosSize(RectF rect) {
        return isCosWidthDriven() ? rect.width() : rect.height();
    }

    private float cosRatio(RectF rect) {
        return isCosWidthDriven() ? rect.height() / Math.max(1f, rect.width())
                : rect.width() / Math.max(1f, rect.height());
    }

    private void setCosTargets() {
        mCosSprings[COS_X].target = mTargetRect.centerX();
        mCosSprings[COS_Y].target = getTrackedYFromRect(mTargetRect);
        mCosSprings[COS_SIZE].target = cosSize(mTargetRect);
        mCosSprings[COS_RATIO].target = cosRatio(mTargetRect);
        mCosSprings[COS_RADIUS].target = 1f;
    }

    private void startCosSprings(Context context, PointF velocityPxPerMs) {
        if (mCosSprings == null) {
            // Stretches the motion along with the animator duration scale.
            float scale = Math.max(ValueAnimator.getDurationScale(), 0.01f);
            LauncherMotion motion = LauncherMotion.get(context);
            scale /= motion.closeSpeed / 100f;
            mCosFadeEnd = motion.closeFade / 100f;
            if (motion.ios) {
                // iOS keeps the window until it is nearly the size of its icon.
                mCosFadeEnd = Math.min(1f, mCosFadeEnd + 0.25f);
                mCosFadeLength = 0.15f;
            }
            float damping = motion.closeDamping / 100f;
            float cornerScale = scale / (motion.cornerSpeed / 100f);
            CosMotion m = motion.ios && mCosMotion != CosMotion.ISLAND
                    ? CosMotion.IOS : mCosMotion;
            mCosSprings = new CosSpring[]{
                    new CosSpring(m.moveStiffness, Math.min(1f, m.damping * damping),
                            scale, 1f),
                    new CosSpring(m.moveStiffness, Math.min(1f, m.dampingY * damping),
                            scale, 1f),
                    new CosSpring(m.stiffness, m.damping, scale, 1f),
                    new CosSpring(m.stiffness, m.damping, scale, 0.001f),
                    new CosSpring(COS_RADIUS_STIFFNESS, 1f, cornerScale, 0.001f)};
            mCosSprings[COS_SIZE].value = cosSize(mStartRect);
            mCosSprings[COS_RATIO].value = cosRatio(mStartRect);
        }
        mCosSprings[COS_X].value = mCurrentCenterX;
        mCosSprings[COS_Y].value = mCurrentY;
        setCosTargets();
        if (mCosMotion == CosMotion.BACK) {
            velocityPxPerMs = new PointF();
        }

        // The lower the target, the more of the finger's speed the window keeps.
        float low = Utilities.boundToRange(mTargetRect.centerY()
                / context.getResources().getDisplayMetrics().heightPixels, 0f, 1f);
        float maxX = Utilities.mapRange(low, 9f, 10f);
        float maxY = Utilities.mapRange(low, 6f, 10f);
        float vx = Utilities.boundToRange(
                velocityPxPerMs.x * Utilities.mapRange(low, 0.4f, 0.6f), -maxX, maxX);
        float vy = Utilities.boundToRange(
                velocityPxPerMs.y * Utilities.mapRange(low, 0.2f, 0.6f), -maxY, maxY);
        float vSize = Utilities.boundToRange(
                vy * Utilities.mapRange(low, 1.5f, 1.3f), -10f, 10f) * 1000;
        float sizeChange = cosSize(mTargetRect) - cosSize(mStartRect);
        if (mCosMotion == CosMotion.ISLAND) {
            // A hard flick would shrink the window away before it gets there.
            vSize = sizeChange * COS_ISLAND_PULL;
        }
        float ratioChange = cosRatio(mTargetRect) - cosRatio(mStartRect);
        float vRatio = Math.abs(sizeChange) < 1f ? 0f : Math.copySign(
                Math.min(Math.abs(ratioChange * vSize / sizeChange), 5f), vSize);
        mCosSprings[COS_X].velocity = vx * 1000;
        mCosSprings[COS_Y].velocity = vy * Utilities.mapRange(low, 0.2f, 0.3f) * 1000;
        mCosSprings[COS_SIZE].velocity = vSize;
        mCosSprings[COS_RATIO].velocity = vRatio;
        mCosSprings[COS_RADIUS].velocity = 0f;

        setCanRelease(false);
        mAnimsStarted = true;
        mCosLastFrameNanos = 0;
        Choreographer.getInstance().postFrameCallback(mCosFrame);
    }

    private void onCosFrame(long frameTimeNanos) {
        if (!mAnimsStarted || mPaused || isEnded()) {
            return;
        }
        // Already one step along on the first frame, so the window does not stop where the finger
        // let go of it.
        long step = mCosLastFrameNanos == 0
                ? Choreographer.getInstance().getFrameIntervalNanos()
                : frameTimeNanos - mCosLastFrameNanos;
        mCosLastFrameNanos = frameTimeNanos;
        boolean atRest = true;
        for (CosSpring spring : mCosSprings) {
            atRest &= spring.advance(step / 1e9);
        }
        if (atRest) {
            end();
            return;
        }
        readCosSprings();
        onUpdate();
        if (mAnimsStarted && !mPaused) {
            Choreographer.getInstance().postFrameCallback(mCosFrame);
        }
    }

    private void readCosSprings() {
        mCurrentCenterX = mCosSprings[COS_X].value;
        mCurrentY = mCosSprings[COS_Y].value;
        mCosRadiusProgress = mCosSprings[COS_RADIUS].value;
        float change = cosSize(mTargetRect) - cosSize(mStartRect);
        mCurrentScaleProgress = Math.abs(change) < 1f ? mCosRadiusProgress
                : (mCosSprings[COS_SIZE].value - cosSize(mStartRect)) / change;
    }

    private void startSprings(Context context, PointF velocityPxPerMs) {
        if (mCos) {
            startCosSprings(context, velocityPxPerMs);
            return;
        }
        // Only tell caller that we ended if both x and y animations have ended.
        OnAnimationEndListener onXEndListener = ((animation, canceled, centerX, velocityX) -> {
            if (mPaused) return;
            mRectXAnimEnded = true;
            maybeOnEnd();
        });
        OnAnimationEndListener onYEndListener = ((animation, canceled, centerY, velocityY) -> {
            if (mPaused) return;
            mRectYAnimEnded = true;
            maybeOnEnd();
        });

        float xVelocityPxPerS = velocityPxPerMs.x * 1000;
        float yVelocityPxPerS = velocityPxPerMs.y * 1000;
        float startX = mCurrentCenterX;
        float endX = mTargetRect.centerX();
        float startY = mCurrentY;
        float endY = getTrackedYFromRect(mTargetRect);
        float minVisibleChange = Math.abs(1f / mStartRect.height());

        ResourceProvider rp = DynamicResource.provider(context);
        long minVelocityXPxPerS = rp.getInt(R.dimen.swipe_up_min_velocity_x_px_per_s);
        long maxVelocityXPxPerS = rp.getInt(R.dimen.swipe_up_max_velocity_x_px_per_s);
        long minVelocityYPxPerS = rp.getInt(R.dimen.swipe_up_min_velocity_y_px_per_s);
        long maxVelocityYPxPerS = rp.getInt(R.dimen.swipe_up_max_velocity_y_px_per_s);
        float fallOffFactor = rp.getFloat(R.dimen.swipe_up_max_velocity_fall_off_factor);

        // We want the actual initial velocity to never dip below the minimum, and to taper off
        // once it's above the soft cap so that we can prevent the window from flying off
        // screen, while maintaining a natural feel.
        xVelocityPxPerS = adjustVelocity(
                xVelocityPxPerS, minVelocityXPxPerS, maxVelocityXPxPerS, fallOffFactor);
        yVelocityPxPerS = adjustVelocity(
                yVelocityPxPerS, minVelocityYPxPerS, maxVelocityYPxPerS, fallOffFactor);

        mRectXSpring =
                new SpringAnimation(this, RECT_CENTER_X)
                        .setSpring(
                                new SpringForce(endX)
                                        .setStiffness(mStiffnessX)
                                        .setDampingRatio(mDampingX)
                        ).setStartValue(startX)
                        .setStartVelocity(xVelocityPxPerS)
                        .addEndListener(onXEndListener);

        mRectYSpring =
                new SpringAnimation(this, RECT_Y)
                        .setSpring(
                                new SpringForce(endY)
                                        .setStiffness(mStiffnessY)
                                        .setDampingRatio(mDampingY)
                        )
                        .setStartValue(startY)
                        .setStartVelocity(yVelocityPxPerS)
                        .addEndListener(onYEndListener);

        float scaleVelocity = velocityPxPerMs.y * minVisibleChange;
        float dampingZ = rp.getFloat(R.dimen.swipe_up_rect_scale_damping_ratio_v2);
        mRectScaleAnim =
                new SpringAnimation(this, RECT_SCALE_PROGRESS)
                        .setSpring(
                                new SpringForce(1f)
                                        .setStiffness(mRectStiffness)
                                        .setDampingRatio(dampingZ))
                        .setStartVelocity(scaleVelocity)
                        .setMaxValue(1f)
                        .setMinimumVisibleChange(minVisibleChange)
                        .addEndListener((animation, canceled, value, velocity) -> {
                            if (mPaused) return;
                            mRectScaleAnimEnded = true;
                            maybeOnEnd();
                        });

        setCanRelease(false);
        mAnimsStarted = true;

        mRectXSpring.start();
        mRectYSpring.start();

        mRectScaleAnim.start();
    }

    public void end() {
        mPaused = false;
        if (mAnimsStarted && mCos) {
            Choreographer.getInstance().removeFrameCallback(mCosFrame);
            setCosTargets();
            for (CosSpring spring : mCosSprings) {
                spring.value = spring.target;
                spring.velocity = 0f;
            }
            readCosSprings();
            mCurrentScaleProgress = 1f;
            onUpdate();
        } else if (mAnimsStarted) {
            if (mRectXSpring.canSkipToEnd()) {
                mRectXSpring.skipToEnd();
            }
            if (mRectYSpring.canSkipToEnd()) {
                mRectYSpring.skipToEnd();
            }
            if (mRectScaleAnim.canSkipToEnd()) {
                mRectScaleAnim.skipToEnd();
            }
            mCurrentScaleProgress = mRectScaleAnim.getSpring().getFinalPosition();

            // Ensures that we end the animation with the final values.
            mRectXAnimEnded = false;
            mRectYAnimEnded = false;
            mRectScaleAnimEnded = false;
            onUpdate();
        }

        mRectXAnimEnded = true;
        mRectYAnimEnded = true;
        mRectScaleAnimEnded = true;
        maybeOnEnd();
    }

    private boolean isEnded() {
        return mRectXAnimEnded && mRectYAnimEnded && mRectScaleAnimEnded;
    }

    private void onUpdate() {
        if (isEnded()) {
            // Prevent further updates from being called. This can happen between callbacks for
            // ending the x/y/scale animations.
            return;
        }

        if (!mOnUpdateListeners.isEmpty()) {
            float currentWidth = Utilities.mapRange(mCurrentScaleProgress, mStartRect.width(),
                    mTargetRect.width());
            float currentHeight = Utilities.mapRange(mCurrentScaleProgress, mStartRect.height(),
                    mTargetRect.height());
            if (mCos) {
                float size = mCosSprings[COS_SIZE].value;
                float other = size * mCosSprings[COS_RATIO].value;
                currentWidth = isCosWidthDriven() ? size : other;
                currentHeight = isCosWidthDriven() ? other : size;
                float top = mCurrentY - mCosAnchor * currentHeight;
                mCurrentRect.set(mCurrentCenterX - currentWidth / 2, top,
                        mCurrentCenterX + currentWidth / 2, top + currentHeight);
            } else switch (mTracking) {
                case TRACKING_TOP:
                    mCurrentRect.set(mCurrentCenterX - currentWidth / 2,
                            mCurrentY,
                            mCurrentCenterX + currentWidth / 2,
                            mCurrentY + currentHeight);
                    break;
                case TRACKING_BOTTOM:
                    mCurrentRect.set(mCurrentCenterX - currentWidth / 2,
                            mCurrentY - currentHeight,
                            mCurrentCenterX + currentWidth / 2,
                            mCurrentY);
                    break;
                case TRACKING_CENTER:
                    mCurrentRect.set(mCurrentCenterX - currentWidth / 2,
                            mCurrentY - currentHeight / 2,
                            mCurrentCenterX + currentWidth / 2,
                            mCurrentY + currentHeight / 2);
                    break;
            }
            for (OnUpdateListener onUpdateListener : mOnUpdateListeners) {
                // Only the rect follows the bounce past the target; progress-driven effects
                // (alpha, corner radius, home play fraction) stay within [0, 1].
                onUpdateListener.onUpdate(mCurrentRect, Math.min(1f, mCurrentScaleProgress));
            }
        }
    }

    private void maybeOnEnd() {
        if (mAnimsStarted && isEnded()) {
            mAnimsStarted = false;
            setCanRelease(true);
            for (Animator.AnimatorListener animatorListener : mAnimatorListeners) {
                animatorListener.onAnimationEnd(null);
            }
        }
    }

    public void cancel() {
        if (mAnimsStarted) {
            for (OnUpdateListener onUpdateListener : mOnUpdateListeners) {
                onUpdateListener.onCancel();
            }
        }
        end();
    }

    /**
     * Modify the given velocity so that it's never below the minimum value, and falls off by the
     * given factor once it goes above the maximum value.
     * In order for the max soft cap to be enforced, the fall-off factor must be >1.
     */
    private static float adjustVelocity(float velocity, long min, long max, float factor) {
        float sign = Math.signum(velocity);
        float magnitude = Math.abs(velocity);

        // If the absolute velocity is less than the min, bump it up.
        if (magnitude < min) {
            return min * sign;
        }

        // If the absolute velocity falls between min and max, or the fall-off factor is invalid,
        // do nothing.
        if (magnitude <= max || factor <= 1) {
            return velocity;
        }

        // Scale the excess velocity by the fall-off factor.
        float excess = magnitude - max;
        float scaled = (float) Math.pow(excess, 1f / factor);
        return (max + scaled) * sign;
    }

    private static final int COS_X = 0;
    private static final int COS_Y = 1;
    private static final int COS_SIZE = 2;
    private static final int COS_RATIO = 3;
    private static final int COS_RADIUS = 4;
    private static final float COS_RADIUS_STIFFNESS = 400f;
    // How fast the island pulls a window in from the start, in flights per second.
    private static final float COS_ISLAND_PULL = 9f;

    /** The springs OxygenOS 17 flies a closing window on; into the island, those of iOS. */
    public enum CosMotion {
        SWIPE_HOME(200f, 200f, 0.82f, 0.80f),
        BACK(250f, 250f, 0.84f, 0.84f),
        ISLAND(100f, 220f, 1f, 0.7f),
        IOS(650f, 330f, 1f, 1f);

        final float stiffness;
        final float moveStiffness;
        final float damping;
        final float dampingY;

        CosMotion(float stiffness, float moveStiffness, float damping, float dampingY) {
            this.stiffness = stiffness;
            this.moveStiffness = moveStiffness;
            this.damping = damping;
            this.dampingY = dampingY;
        }
    }

    /**
     * One value on a spring, solved exactly for each step. All of a flight's springs are advanced
     * together, for a single surface transaction a frame.
     */
    private static final class CosSpring {
        private final double mOmega;
        private final double mDamping;
        private final float mVisibleChange;
        float value;
        float velocity;
        float target;

        CosSpring(float stiffness, float damping, float durationScale, float visibleChange) {
            mOmega = Math.sqrt(stiffness) / durationScale;
            mDamping = damping;
            mVisibleChange = visibleChange;
        }

        /** Returns whether the value has come to rest at its target. */
        boolean advance(double seconds) {
            double x = value - target;
            double decay = mDamping * mOmega;
            double e = Math.exp(-decay * seconds);
            double b;
            if (mDamping < 1) {
                double w = mOmega * Math.sqrt(1 - mDamping * mDamping);
                double cos = Math.cos(w * seconds);
                double sin = Math.sin(w * seconds);
                b = (velocity + decay * x) / w;
                value = (float) (target + e * (x * cos + b * sin));
                velocity = (float) (e * ((b * w - decay * x) * cos - (x * w + decay * b) * sin));
            } else {
                b = velocity + decay * x;
                value = (float) (target + e * (x + b * seconds));
                velocity = (float) (e * (velocity - decay * b * seconds));
            }
            return Math.abs(value - target) < mVisibleChange
                    && Math.abs(velocity) < mVisibleChange * 60;
        }
    }

    public interface OnUpdateListener {
        /**
         * Called when an update is made to the animation.
         * @param currentRect The rect of the window.
         * @param progress [0, 1] The progress of the rect scale animation.
         */
        void onUpdate(RectF currentRect, float progress);

        default void onCancel() { }
    }

    private abstract static class SpringConfig {
        protected RectF startRect;
        protected RectF targetRect;
        protected @Tracking int tracking;
        protected float stiffnessX;
        protected float stiffnessY;
        protected float dampingX;
        protected float dampingY;
        protected float rectStiffness;
        protected boolean cos;
        protected float cosAnchor = 0.5f;
        protected float minVisChange;
        protected int maxVelocityPxPerS;

        private SpringConfig(Context context, RectF start, RectF target) {
            startRect = start;
            targetRect = target;

            ResourceProvider rp = DynamicResource.provider(context);
            minVisChange = rp.getDimension(R.dimen.swipe_up_fling_min_visible_change);
            maxVelocityPxPerS = (int) rp.getDimension(R.dimen.swipe_up_max_velocity);
        }
    }

    /**
     * Standard spring configuration parameters.
     */
    public static class DefaultSpringConfig extends SpringConfig {

        public DefaultSpringConfig(Context context, DeviceProfile deviceProfile,
                RectF startRect, RectF targetRect) {
            super(context, startRect, targetRect);

            ResourceProvider rp = DynamicResource.provider(context);
            tracking = getDefaultTracking(deviceProfile);
            stiffnessX = rp.getFloat(R.dimen.swipe_up_rect_x_stiffness);
            stiffnessY = rp.getFloat(R.dimen.swipe_up_rect_y_stiffness);
            dampingX = rp.getFloat(R.dimen.swipe_up_rect_x_damping_ratio);
            dampingY = rp.getFloat(R.dimen.swipe_up_rect_y_damping_ratio);
            rectStiffness = rp.getFloat(R.dimen.swipe_up_rect_scale_stiffness_v2);
            cos = QuickstepTransitionManager.cosExperience(context);
            if (deviceProfile != null) {
                // From the top of the first row of icons down to the middle of the dock.
                float top = deviceProfile.getWorkspaceProfile().getWorkspacePadding().top;
                float bottom = deviceProfile.getDeviceProperties().getHeightPx();
                cosAnchor = 0.5f * Utilities.boundToRange(
                        (targetRect.top - top) / Math.max(1f, bottom - top), 0f, 1f);
            }

            this.startRect = startRect;
            this.targetRect = targetRect;
        }

        private @Tracking int getDefaultTracking(@Nullable DeviceProfile deviceProfile) {
            @Tracking int tracking;
            if (deviceProfile == null) {
                tracking = startRect.bottom < targetRect.bottom
                        ? TRACKING_BOTTOM
                        : TRACKING_TOP;
            } else {
                int heightPx = deviceProfile.getDeviceProperties().getHeightPx();
                Rect padding = deviceProfile.getWorkspaceProfile().getWorkspacePadding();

                final float topThreshold = heightPx / 3f;
                final float bottomThreshold = deviceProfile.getDeviceProperties().getHeightPx() - padding.bottom;

                if (targetRect.bottom > bottomThreshold) {
                    tracking = TRACKING_CENTER;
                } else if (targetRect.top < topThreshold) {
                    tracking = TRACKING_TOP;
                } else {
                    tracking = TRACKING_CENTER;
                }
            }
            return tracking;
        }
    }

    /**
     * Spring configuration parameters for widgets.
     */
    public static class WidgetSpringConfig extends DefaultSpringConfig {
        public WidgetSpringConfig(Context context, DeviceProfile deviceProfile,
                RectF startRect, RectF targetRect) {
            super(context, deviceProfile, startRect, targetRect);
            ResourceProvider rp = DynamicResource.provider(context);
            stiffnessX = rp.getFloat(R.dimen.widget_x_stiffness);
            stiffnessY = rp.getFloat(R.dimen.widget_y_stiffness);
            rectStiffness = rp.getFloat(R.dimen.widget_rect_scale_stiffness);
        }
    }

    /**
     * Spring configuration parameters for Taskbar/Hotseat items on devices that have a taskbar.
     */
    public static class TaskbarHotseatSpringConfig extends DefaultSpringConfig {
        public TaskbarHotseatSpringConfig(Context context, DeviceProfile deviceProfile,
                RectF start, RectF target) {
            super(context, deviceProfile, start, target);
            tracking = TRACKING_CENTER;
        }
    }

}

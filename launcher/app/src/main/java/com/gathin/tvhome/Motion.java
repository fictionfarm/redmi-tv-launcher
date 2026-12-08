package com.gathin.tvhome;

import android.animation.ValueAnimator;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.Log;

import androidx.dynamicanimation.animation.SpringAnimation;
import androidx.dynamicanimation.animation.SpringForce;

/** Reduced motion (config.xml reduced_motion): the one spring and the one time limit every animation uses then. */
final class Motion {

    /** The longest any reduced-motion animation runs, in milliseconds. */
    static final int REDUCED_MS = 90;
    /** Critically damped (no bounce) and stiff enough that any move, even across the screen, settles in 5 frames. */
    static final float REDUCED_STIFFNESS = 15000f;
    /** The spring stops once it is within this many pixels of its target. */
    static final float REDUCED_MIN_CHANGE = 2f;

    private Motion() {
    }

    static void reduce(SpringAnimation spring) {
        spring.setSpring(new SpringForce().setStiffness(REDUCED_STIFFNESS).setDampingRatio(SpringForce.DAMPING_RATIO_NO_BOUNCY));
        spring.setMinimumVisibleChange(REDUCED_MIN_CHANGE);
    }

    private static boolean realTime;
    /** Held here: ValueAnimator keeps its scale listeners only weakly. */
    private static Object scaleListener;

    /**
     * real_time_motion: the TV's animator duration scale (0.5 on the MiTV-ASTR0) shortens every ValueAnimator in the
     * process, while the springs never followed it, so Home's fades and its springs ran at two speeds. This sets the
     * process's own scale back to 1 whenever the TV's is between 0 and 1, now and each time Android hands it a new one;
     * 0, animations off, is left as it is. Call once a window is attached: the first window sets the scale too.
     */
    static void realTime(android.content.Context ctx) {
        if (!realTime) {
            realTime = true;
            if (Build.VERSION.SDK_INT >= 33) listenForScale();
        }
        float scale = currentScale(ctx);
        if (!(scale > 0f && scale < 1f)) return;
        try {
            ValueAnimator.class.getDeclaredMethod("setDurationScale", float.class).invoke(null, 1f);
            Log.i("TvHome.Motion", "real_time_motion: animator scale " + scale + " -> " + currentScale(ctx));
        } catch (Throwable t) {
            Log.w("TvHome.Motion", "real_time_motion unavailable: " + t);
        }
    }

    @android.annotation.TargetApi(33)
    private static void listenForScale() {
        ValueAnimator.DurationScaleChangeListener l = scale -> {
            if (scale > 0f && scale < 1f) {
                new Handler(Looper.getMainLooper()).post(() -> realTime(null));
            }
        };
        scaleListener = l;
        ValueAnimator.registerDurationScaleChangeListener(l);
    }

    private static float currentScale(android.content.Context ctx) {
        if (Build.VERSION.SDK_INT >= 33) return ValueAnimator.getDurationScale();
        if (ctx == null) return 1f;
        return Settings.Global.getFloat(ctx.getContentResolver(), Settings.Global.ANIMATOR_DURATION_SCALE, 1f);
    }
}

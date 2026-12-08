package com.gathin.tvhome;

import android.graphics.Bitmap;
import android.graphics.Matrix;
import android.os.SystemClock;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * What the glass sees (liquid_glass): Home's wallpaper as it is on screen, blurred, in two strengths. The picture is
 * blurred lightly, a quarter of the screen across, for glass that lets the wallpaper through (the clock pill); the
 * frost is blurred about three times as far, an eighth across, for panels that carry text (Control Center, the App
 * library), as Apple's regular glass frosts what is behind it. With them the picture itself, as sharp as the screen
 * shows it (any size, centre-cropped over the screen like the wallpaper), for clear glass that has nothing but the
 * wallpaper behind it. Home publishes each set it shows; LiquidGlass samples one at the place on screen it is drawn. A
 * set that crossfades in is published with the fade's length, and the glass fades from the old set at the same pace.
 * Main thread only.
 */
final class Backdrop {
    interface Listener {
        void onBackdropChanged();
    }

    private static Bitmap picture, frost, sharp;
    /** The set a running fade started from, or null. */
    private static Bitmap previous, previousFrost, previousSharp;
    private static long fadeStart;
    private static int fadeMs;
    private static final List<WeakReference<Listener>> listeners = new ArrayList<>();

    private Backdrop() {
    }

    /** The lightly blurred screen-shaped copy of the wallpaper on Home now, or null (no wallpaper, none decoded yet). */
    static Bitmap get() {
        return picture;
    }

    /** The frosted copy, or the light one when there is no frosted copy. */
    static Bitmap frost() {
        return frost != null ? frost : picture;
    }

    /**
     * The wallpaper as sharp as the screen shows it (Home's own bitmap, released by Home once a newer one is on
     * screen), or the light copy where there is none or it has been released. Lay it out with {@link #place}.
     */
    static Bitmap sharp() {
        return sharp != null && !sharp.isRecycled() ? sharp : picture;
    }

    /** The light picture the glass fades from while a fade runs; null once it has run (or without one). */
    static Bitmap previous() {
        if (previous != null && blend() >= 1f) previous = previousFrost = previousSharp = null;
        return previous;
    }

    /** The sharp picture the glass fades from while a fade runs, or null. */
    static Bitmap previousSharp() {
        if (previous() == null) return null;
        return previousSharp != null && !previousSharp.isRecycled() ? previousSharp : previous;
    }

    /**
     * Sets {@code m} to draw {@code pic} as a picture centre-cropped over a {@code screenW} by {@code screenH} screen,
     * moved so that the screen's point ({@code left}, {@code top}) is at the origin. The blurred copies have the
     * screen's shape, so for them it is a plain scale.
     */
    static void place(Matrix m, Bitmap pic, int screenW, int screenH, float left, float top) {
        float s = Math.max(screenW / (float) pic.getWidth(), screenH / (float) pic.getHeight());
        m.setScale(s, s);
        m.postTranslate((screenW - pic.getWidth() * s) / 2f - left, (screenH - pic.getHeight() * s) / 2f - top);
    }

    /** The frosted picture the glass fades from while a fade runs, or null. */
    static Bitmap previousFrost() {
        return previous() == null ? null : previousFrost != null ? previousFrost : previous;
    }

    /** How far the fade from the previous pair to this one has come, 0 to 1, linear like the wallpaper's. */
    static float blend() {
        if (previous == null || fadeMs <= 0) return 1f;
        return Math.min(1f, Math.max(0f, (SystemClock.uptimeMillis() - fadeStart) / (float) fadeMs));
    }

    static void publish(Bitmap blurred) {
        publish(blurred, null, null, 0);
    }

    /**
     * A new set behind the glass, faded in over {@code fadeMs} (0: at once); {@code frosted} null when there is no
     * frosted copy, {@code sharper} when there is no sharp picture. A fade that starts while another runs starts from
     * that one's newer set, as the wallpaper's own crossfade does.
     */
    static void publish(Bitmap blurred, Bitmap frosted, Bitmap sharper, int fadeMs) {
        if (blurred == picture && frosted == frost && sharper == sharp) return;
        previous = fadeMs > 0 ? picture : null;
        previousFrost = fadeMs > 0 ? frost : null;
        previousSharp = fadeMs > 0 ? sharp : null;
        Backdrop.fadeMs = fadeMs;
        fadeStart = SystemClock.uptimeMillis();
        picture = blurred;
        frost = frosted;
        sharp = sharper;
        Iterator<WeakReference<Listener>> it = listeners.iterator();
        while (it.hasNext()) {
            Listener l = it.next().get();
            if (l == null) it.remove();
            else l.onBackdropChanged();
        }
    }

    static void listen(Listener l) {
        for (WeakReference<Listener> ref : listeners) if (ref.get() == l) return;
        listeners.add(new WeakReference<>(l));
    }

    static void unlisten(Listener l) {
        Iterator<WeakReference<Listener>> it = listeners.iterator();
        while (it.hasNext()) {
            Listener other = it.next().get();
            if (other == null || other == l) it.remove();
        }
    }
}

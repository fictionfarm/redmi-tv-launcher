package com.gathin.tvhome;

import android.content.Context;
import android.graphics.Rect;
import android.media.AudioAttributes;
import android.media.SoundPool;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;

/**
 * ui_sounds: Home's own focus and open sounds (res/raw/ui_move, ui_select, made from sine partials for this launcher)
 * in place of the system's tick, on Home and in Control Center. Only while the TV's own touch sounds are on
 * (Settings.System.SOUND_EFFECTS_ENABLED): turning those off silences these too.
 *
 * The system plays its tick from ViewRootImpl after a key went unhandled and focus moved. To replace it rather than
 * play over it, navigate() does that same focus move first and consumes the key, and views that play a click
 * (tiles, Control Center's buttons) have their sound effects off while this is enabled.
 */
final class UiSounds {
    /** Relative to the system (sonification) volume, so they land near the system tick's loudness. */
    private static final float MOVE_VOLUME = 0.45f;
    private static final float SELECT_VOLUME = 0.55f;
    /** Held arrows repeat about every 50 ms; a tick on each would buzz. */
    private static final long MOVE_GAP_MS = 70;

    private static SoundPool pool;
    private static int move, select;
    private static boolean enabled;
    private static boolean systemOn = true;
    private static long lastMove;

    private UiSounds() {
    }

    /** Loads the sounds once per process when ui_sounds is on; a no-op otherwise. */
    static void init(Context context, boolean uiSounds) {
        if (!uiSounds || pool != null) {
            if (uiSounds) refresh(context);
            return;
        }
        Context app = context.getApplicationContext();
        pool = new SoundPool.Builder()
                .setMaxStreams(2)
                .setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build())
                .build();
        move = pool.load(app, R.raw.ui_move, 1);
        select = pool.load(app, R.raw.ui_select, 1);
        enabled = true;
        refresh(context);
    }

    /** True when ui_sounds is on in the theme: views should not play the system click themselves. */
    static boolean enabled() {
        return enabled;
    }

    /** Reads the TV's touch sounds switch again (Home's onResume, Control Center opening). */
    static void refresh(Context context) {
        systemOn = Settings.System.getInt(context.getContentResolver(), Settings.System.SOUND_EFFECTS_ENABLED, 1) != 0;
    }

    static boolean on() {
        return enabled && systemOn;
    }

    static void move() {
        if (!on()) return;
        long now = SystemClock.uptimeMillis();
        if (now - lastMove < MOVE_GAP_MS) return;
        lastMove = now;
        pool.play(move, MOVE_VOLUME, MOVE_VOLUME, 1, 0, 1f);
    }

    static void select() {
        if (on()) pool.play(select, SELECT_VOLUME, SELECT_VOLUME, 2, 0, 1f);
    }

    /**
     * An arrow nothing in the window handled: moves focus as ViewRootImpl would (focusSearch from the focused view,
     * the focused rectangle carried over, then dispatchUnhandledMove) and plays the move sound instead of the
     * system's. Returns false, leaving the key to the system, when the sounds are off, nothing is focused, or the
     * key is not a plain arrow press.
     */
    static boolean navigate(View root, KeyEvent event) {
        if (!on() || event.getAction() != KeyEvent.ACTION_DOWN || !event.hasNoModifiers()
                || !(root instanceof ViewGroup)) return false;
        int direction;
        switch (event.getKeyCode()) {
            case KeyEvent.KEYCODE_DPAD_LEFT: direction = View.FOCUS_LEFT; break;
            case KeyEvent.KEYCODE_DPAD_RIGHT: direction = View.FOCUS_RIGHT; break;
            case KeyEvent.KEYCODE_DPAD_UP: direction = View.FOCUS_UP; break;
            case KeyEvent.KEYCODE_DPAD_DOWN: direction = View.FOCUS_DOWN; break;
            default: return false;
        }
        ViewGroup group = (ViewGroup) root;
        View focused = group.findFocus();
        if (focused == null) return false;
        View next = focused.focusSearch(direction);
        if (next != null && next != focused) {
            Rect r = new Rect();
            focused.getFocusedRect(r);
            try {
                group.offsetDescendantRectToMyCoords(focused, r);
                group.offsetRectIntoDescendantCoords(next, r);
            } catch (IllegalArgumentException notDescendant) {
                return false;
            }
            if (next.requestFocus(direction, r)) {
                move();
                return true;
            }
        }
        return group.dispatchUnhandledMove(focused, direction);
    }
}

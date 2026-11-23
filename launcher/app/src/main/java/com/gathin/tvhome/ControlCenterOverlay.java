package com.gathin.tvhome;

import android.accessibilityservice.AccessibilityService;
import android.content.Context;
import android.graphics.PixelFormat;
import android.view.ContextThemeWrapper;
import android.view.KeyEvent;
import android.view.WindowManager;

/**
 * Control Center in an accessibility overlay window of the bound key helper: over Home, an app or an HDMI input
 * without pausing it, so a game on the PlayStation keeps its picture and sound while the panel is up (Xiaomi's HDMI
 * player stops both when an activity covers it). The window takes the remote's keys while it shows; Home closes it,
 * as Back does, and so does the screen going off.
 */
final class ControlCenterOverlay implements ControlCenter.Host {

    private static ControlCenterOverlay showing;
    /** Home pressed while the panel was up: the rest of that press (its hold, its release) is swallowed. */
    private static boolean swallowHome;

    private final WindowManager windows;
    private final ControlCenter center;

    private ControlCenterOverlay(AccessibilityService service) {
        windows = service.getSystemService(WindowManager.class);
        Context ui = new ContextThemeWrapper(LauncherLocale.wrap(service),
                android.R.style.Theme_DeviceDefault_NoActionBar_Fullscreen);
        center = new ControlCenter(ui, this);
    }

    /** Opens the panel, or closes it if it is up (the "control_center" action word). */
    static void toggle(AccessibilityService service) {
        if (showing != null) {
            showing.center.close();
            return;
        }
        ControlCenterOverlay overlay = new ControlCenterOverlay(service);
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                PixelFormat.TRANSLUCENT);
        lp.setTitle("ControlCenter");
        lp.windowAnimations = 0;
        try {
            overlay.windows.addView(overlay.center.view(), lp);
            showing = overlay;
        } catch (RuntimeException refused) {
            // no overlay (the helper is going away): the activity is the other way to show it
            RemoteKeys.startControlCenterActivity(service);
        }
    }

    static boolean isShowing() {
        return showing != null;
    }

    /** Takes the panel down without its animation (the screen went off, the helper is unbinding). */
    static void hideNow() {
        if (showing != null) showing.dismiss();
    }

    /**
     * HomeKeyService, for every Home key event before anything else sees it: while the panel is up, Home closes it
     * and goes no further, its hold included. True when the event was taken.
     */
    static boolean homeKey(KeyEvent event) {
        if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0 && showing != null) {
            showing.center.close();
            swallowHome = true;
            return true;
        }
        if (!swallowHome) return false;
        if (event.getAction() == KeyEvent.ACTION_UP) swallowHome = false;
        return true;
    }

    @Override
    public void dismiss() {
        if (showing == this) showing = null;
        try {
            windows.removeViewImmediate(center.view());
        } catch (IllegalArgumentException notAttached) {
            // already gone
        }
    }
}

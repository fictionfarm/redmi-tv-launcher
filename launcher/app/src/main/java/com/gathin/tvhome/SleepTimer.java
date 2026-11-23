package com.gathin.tvhome;

import android.accessibilityservice.AccessibilityService;
import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;

/**
 * Control Center's sleep timer: the TV goes to standby once the chosen time is up, through HomeKeyService's
 * lock-screen action (as the Sleep button does), so it needs that helper bound. One timer at a time; it is kept as a
 * wall-clock time with the boot it was set in, so a restart forgets it, and HomeKeyService cancels it when the screen
 * turns off, so a TV switched off by hand and on again later is not put to sleep by a timer from before.
 *
 * Timed on the main thread of this process, which the bound key helper keeps alive: without the exact-alarm
 * permission Android 14 widens an alarm's window to at least ten minutes, too late for a sleep timer. That alarm is
 * still set, as a backstop should the process go; HomeKeyService also re-arms the timer when it binds again.
 */
final class SleepTimer {
    private SleepTimer() {
    }

    /** The choices, in minutes, as Apple TV offers them: a quarter of an hour to two hours. */
    static final int[] MINUTES = {15, 30, 60, 90, 120};

    private static final String PREFS = "sleep_timer";
    private static final String AT = "at";
    private static final String BOOT = "boot";
    private static final String CHOSEN = "minutes";
    /** A tick this close to the time counts as on time (the main thread may run it a little early or late). */
    private static final long SLACK_MS = 1000L;

    private static Handler handler;
    private static Context app;
    private static final Runnable TICK = () -> {
        if (app != null) check(app);
    };

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static int boot(Context ctx) {
        return Settings.Global.getInt(ctx.getContentResolver(), Settings.Global.BOOT_COUNT, -1);
    }

    private static PendingIntent fire(Context ctx) {
        return PendingIntent.getBroadcast(ctx, 0, new Intent(ctx, Fire.class),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private static Handler handler() {
        if (handler == null) handler = new Handler(Looper.getMainLooper());
        return handler;
    }

    private static void arm(Context ctx, long delayMs) {
        app = ctx.getApplicationContext();
        handler().removeCallbacks(TICK);
        handler().postDelayed(TICK, Math.max(0, delayMs));
    }

    static void set(Context ctx, int minutes) {
        long at = System.currentTimeMillis() + minutes * 60_000L;
        prefs(ctx).edit().putLong(AT, at).putInt(BOOT, boot(ctx)).putInt(CHOSEN, minutes).apply();
        AlarmManager alarms = ctx.getSystemService(AlarmManager.class);
        if (alarms != null) alarms.set(AlarmManager.RTC_WAKEUP, at, fire(ctx));
        arm(ctx, minutes * 60_000L);
    }

    static void cancel(Context ctx) {
        if (handler != null) handler.removeCallbacks(TICK);
        if (!prefs(ctx).contains(AT)) return;
        prefs(ctx).edit().clear().apply();
        AlarmManager alarms = ctx.getSystemService(AlarmManager.class);
        if (alarms != null) alarms.cancel(fire(ctx));
    }

    /** After the key helper binds again (this process was restarted): carry on with a timer from this boot. */
    static void rearm(Context ctx) {
        long left = remainingMs(ctx);
        if (left > 0) arm(ctx, left);
    }

    /** Milliseconds left, or 0 when no timer runs in this boot. */
    static long remainingMs(Context ctx) {
        SharedPreferences p = prefs(ctx);
        if (!p.contains(AT) || p.getInt(BOOT, -2) != boot(ctx)) return 0;
        return Math.max(0, p.getLong(AT, 0) - System.currentTimeMillis());
    }

    /** The choice the running timer was set with, in minutes; check remainingMs first. */
    static int chosenMinutes(Context ctx) {
        return prefs(ctx).getInt(CHOSEN, 0);
    }

    /** Whole minutes left, rounded up, for the panel: a timer with 10 s to go still reads "1 minute". */
    static int remainingMinutes(Context ctx) {
        long ms = remainingMs(ctx);
        return ms <= 0 ? 0 : (int) ((ms + 59_999L) / 60_000L);
    }

    /** Standby now, through the bound key helper; false when it isn't bound (then nothing happens). */
    static boolean sleepNow() {
        HomeKeyService service = HomeKeyService.running;
        return service != null && service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN);
    }

    /** The tick or the backstop alarm: sleep if this boot's timer is up, wait on if it is not quite. Not if the
     *  screen is already off. */
    private static void check(Context ctx) {
        SharedPreferences p = prefs(ctx);
        if (!p.contains(AT)) return;
        if (p.getInt(BOOT, -2) != boot(ctx)) {
            cancel(ctx);
            return;
        }
        long left = p.getLong(AT, 0) - System.currentTimeMillis();
        if (left > SLACK_MS) {
            arm(ctx, left);
            return;
        }
        cancel(ctx);
        PowerManager power = ctx.getSystemService(PowerManager.class);
        if (power != null && power.isInteractive()) sleepNow();
    }

    /** The backstop alarm. */
    public static final class Fire extends BroadcastReceiver {
        @Override
        public void onReceive(Context context, Intent intent) {
            check(context);
        }
    }
}

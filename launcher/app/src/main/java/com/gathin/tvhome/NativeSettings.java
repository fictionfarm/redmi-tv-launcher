package com.gathin.tvhome;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.ResolveInfo;
import android.provider.Settings;

/**
 * The TV's own settings, for SettingsHubActivity's cards: the hub only shows the choice and opens the page or panel
 * that makes it, so every setting is still made by the TV's settings apps.
 *
 * Xiaomi's settings app (MiTV-ASTR0, checked on the set 12-2026) takes two kinds of request. Its exported
 * SettingsBroadcastReceiver opens a page of its own settings ("sound_settings", "display_settings",
 * "general_settings", "connect_settings", "bluetooth_settings", "security_settings") or a panel over whatever is on
 * screen ("BACKLIGHT_POPUP", "DISPLAY_SETTINGS_POPUP", "display.advanced", "display.expert", "SOUND_EFFECT_POPUP",
 * "INPUTSOURCE_POPUP", "diskinfo"). Some actions open nothing there ("eye_protect", "network_speedtest",
 * "network_diagnose", "DOLBY_POPUP"), so the hub never sends those. Its other pages are activities with actions of
 * their own ("NETWORK_SPEED_TEST" and so on). The Android pages are the AOSP TV settings app's. An activity is offered
 * only where it resolves and is exported; the ones that reset the TV or update its firmware are never asked for. Some
 * activities its manifest declares are missing from the APK on this set (network info, screen fit, sound bar, phone
 * control, casting; NETWORKINFO_SETTINGS and the like) and its gamepad page crashes, so the hub offers none of them.
 */
final class NativeSettings {
    static final String XIAOMI = "com.xiaomi.mitv.settings";
    private static final ComponentName RECEIVER = new ComponentName(XIAOMI, XIAOMI + ".SettingsBroadcastReceiver");
    private static final String AOSP = "com.android.tv.settings";

    private NativeSettings() {
    }

    /** Xiaomi's settings receiver is installed, so its pages and panels can be opened. */
    static boolean xiaomi(Context ctx) {
        try {
            return ctx.getPackageManager().getReceiverInfo(RECEIVER, 0) != null;
        } catch (Exception e) {
            return false;
        }
    }

    /** One of Xiaomi's pages or panels (the action's last part), through its receiver. */
    static void send(Context ctx, String action) {
        ctx.sendBroadcast(new Intent(XIAOMI + "." + action).setComponent(RECEIVER)
                .addFlags(Intent.FLAG_RECEIVER_FOREGROUND));
    }

    /** An activity of Xiaomi's settings app by its action's last part, or null when it is not here or not exported. */
    static Intent xiaomiPage(Context ctx, String action) {
        return exported(ctx, new Intent(XIAOMI + "." + action).setPackage(XIAOMI));
    }

    /** An Android settings page in the TV settings app (or wherever the action resolves), or null. */
    static Intent android(Context ctx, String action) {
        Intent tv = exported(ctx, new Intent(action).setPackage(AOSP));
        return tv != null ? tv : exported(ctx, new Intent(action));
    }

    /** The intent with the activity it resolves to, if that activity is exported and not a stub; else null. */
    private static Intent exported(Context ctx, Intent intent) {
        try {
            ResolveInfo ri = ctx.getPackageManager().resolveActivity(intent, 0);
            ActivityInfo a = ri == null ? null : ri.activityInfo;
            if (a == null || !a.exported || a.name.endsWith("EmptyStubActivity")) return null;
            return intent.setComponent(new ComponentName(a.packageName, a.name));
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** A Settings.System value, or def where it is missing or not readable. */
    static int system(Context ctx, String key, int def) {
        try {
            return Settings.System.getInt(ctx.getContentResolver(), key, def);
        } catch (RuntimeException e) {
            return def;
        }
    }
}

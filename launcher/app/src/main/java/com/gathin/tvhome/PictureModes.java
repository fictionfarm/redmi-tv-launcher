package com.gathin.tvhome;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;

/**
 * The TV's picture mode (Standard, Movie, Game...) on Xiaomi TVs, for Control Center > Picture.
 *
 * Switching goes through Xiaomi's settings app, whose exported SettingsBroadcastReceiver takes
 * "com.xiaomi.mitv.settings.setSceneMode" with an int "scenemode" and passes it to PictureSettingsManager.setSceneMode,
 * the call its own picture menu makes; "DISPLAY_SETTINGS_POPUP" opens that menu (mode, backlight, brightness,
 * contrast, colour...) in a window over whatever is on screen. Reading the current mode and the modes on offer for
 * the current input uses the same middleware the settings app links (the optional mitvmiddlewareimpl library;
 * MiTV-ASTR0's SELinux policy lets an app reach Amlogic's systemcontrol, where the mode lives). Anywhere else none of
 * this is there and the Picture button is left out. Every mode list here is from MiTV-ASTR0's middleware and
 * settings app (MiTVSettings, 11-2026).
 */
final class PictureModes {
    private static final ComponentName RECEIVER = new ComponentName("com.xiaomi.mitv.settings",
            "com.xiaomi.mitv.settings.SettingsBroadcastReceiver");
    private static final String ACTION_SET = "com.xiaomi.mitv.settings.setSceneMode";
    private static final String ACTION_MENU = "com.xiaomi.mitv.settings.DISPLAY_SETTINGS_POPUP";
    /** The SDR modes Xiaomi's menu offers on MiTV-ASTR0, in its order: when the middleware won't say. */
    private static final int[] FALLBACK = {0, 3, 5, 2, 4};

    private PictureModes() {
    }

    /** Xiaomi's settings receiver is there to switch modes (reading the current one may still fail: no check mark). */
    static boolean available(Context ctx) {
        try {
            return ctx.getPackageManager().getReceiverInfo(RECEIVER, 0) != null;
        } catch (Exception e) {
            return false;
        }
    }

    /** The current input's picture mode (PictureSettingsManager.SCENE_MODE_*), or -1. */
    static int current() {
        try {
            Class<?> c = Class.forName("mitv.display.PictureSettingsManager");
            Object manager = c.getMethod("getInstance").invoke(null);
            if (manager == null) return -1;
            return (Integer) c.getMethod("getSceneMode").invoke(manager);
        } catch (Throwable notThere) {
            return -1;
        }
    }

    /** The modes Xiaomi's menu offers for the current input (HDR content has its own set). */
    static int[] offered() {
        try {
            Class<?> tv = Class.forName("mitv.tv.TvContext");
            Object context = tv.getMethod("getInstance").invoke(null);
            Object sources = tv.getMethod("getSourceManager").invoke(context);
            int source = (Integer) Class.forName("mitv.tv.SourceManager").getMethod("getCurrentSource").invoke(sources);
            Class<?> cm = Class.forName("mitv.common.ConfigurationManager");
            Object config = cm.getMethod("getInstance").invoke(null);
            int[] modes = (int[]) cm.getMethod("queryAllSceneModes", int.class).invoke(config, source);
            if (modes != null && modes.length > 0) return modes;
        } catch (Throwable notThere) {
            // the list Xiaomi's menu shows for ordinary (SDR) pictures
        }
        return FALLBACK.clone();
    }

    static void set(Context ctx, int mode) {
        ctx.sendBroadcast(new Intent(ACTION_SET).setComponent(RECEIVER)
                .addFlags(Intent.FLAG_RECEIVER_FOREGROUND).putExtra("scenemode", mode));
    }

    /** Xiaomi's own picture menu, with every setting, over whatever is on screen. */
    static void openMenu(Context ctx) {
        ctx.sendBroadcast(new Intent(ACTION_MENU).setComponent(RECEIVER).addFlags(Intent.FLAG_RECEIVER_FOREGROUND));
    }

    /** A mode's name, as Xiaomi's menu calls it. */
    static String name(Context ctx, int mode) {
        int res;
        switch (mode) {
            case 0: res = R.string.pic_standard; break;
            case 1: res = R.string.pic_user; break;
            case 2: res = R.string.pic_monitor; break;
            case 3: res = R.string.pic_movie; break;
            case 4: res = R.string.pic_game; break;
            case 5: res = R.string.pic_vivid; break;
            case 6: res = R.string.pic_sports; break;
            case 7: res = R.string.pic_hdr_standard; break;
            case 11: res = R.string.pic_dv_bright; break;
            case 12: res = R.string.pic_dv_dark; break;
            case 13: res = R.string.pic_dv_user; break;
            case 14: res = R.string.pic_hlg; break;
            case 15: res = R.string.pic_hdr_game; break;
            case 16: res = R.string.pic_hdr_vivid; break;
            case 17: res = R.string.pic_hdr_movie; break;
            case 18: res = R.string.pic_dv_iq; break;
            case 19: res = R.string.pic_dv_game; break;
            case 20: res = R.string.pic_imax; break;
            case 21: res = R.string.pic_filmmaker; break;
            case 22: res = R.string.pic_hdr_monitor; break;
            case 23: res = R.string.pic_hdr_filmmaker; break;
            case 44: res = R.string.pic_hdr_vivid_format; break;
            default: return ctx.getString(R.string.pic_other, mode);
        }
        return ctx.getString(res);
    }
}

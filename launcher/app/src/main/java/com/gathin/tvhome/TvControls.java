package com.gathin.tvhome;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.media.AudioManager;
import android.provider.Settings;
import android.text.format.DateFormat;
import android.util.Log;

/**
 * The TV settings SettingsHubActivity makes itself instead of opening the TV's page for them, each through the call
 * the TV's own settings make (MiTV-ASTR0, MiTVSettings, read 12-2026):
 *
 * <ul>
 * <li>Picture values (backlight, brightness, contrast, saturation, sharpness) and the colour temperature: Xiaomi's
 * middleware, PictureSettingsManager, as Xiaomi's picture sliders call it (the optional mitvmiddlewareimpl library,
 * the one PictureModes reads). The backlight's range is ConfigurationManager.getPQRange's last row, as Xiaomi's
 * slider takes it; the others are 0-100. Xiaomi also writes backLightForNormal to System, which only its own pages
 * read and an app may not write (a private key), so the value shown is read back from the middleware.</li>
 * <li>Eye protection: Xiaomi's settings receiver, "eye_protect" with op 1 or 0, which switches it where the set has it
 * (isSupportEyeShield) and does nothing elsewhere; read back from the middleware.</li>
 * <li>Key tones: System sound_effects_enabled with AudioManager.loadSoundEffects or unloadSoundEffects, as Xiaomi's
 * sound page does; its page reads the same key. (Xiaomi also keeps the owner's choice in a private key for its sleep
 * mode, which this cannot write.)</li>
 * <li>ADB debugging (Global adb_enabled, Xiaomi's SettingsUtil.setADBStatus), unknown sources (Global
 * install_non_market_apps, SettingsUtil.setNonMarketAppsAllowed), 24-hour time (System time_12_24) and automatic time
 * (Global auto_time): the settings keys, through WRITE_SECURE_SETTINGS, which the install grants.</li>
 * </ul>
 * Everything is looked up by reflection or guarded: where the TV has none of it, the hub keeps opening its pages.
 *
 * <p>Not made here, though the middleware has setters for them: dynamic backlight and smart switching, the switches at
 * the top of Xiaomi's picture page. The middleware sets a vendor property for each (persist.vendor.globaldimming.enable,
 * persist.sys.auto_pc.enable), which SELinux refuses an app, so the call throws (tried on the set 12-2026).
 */
final class TvControls {
    private static final String TAG = "TvHome.TvControls";
    private static final ComponentName RECEIVER = new ComponentName(NativeSettings.XIAOMI,
            NativeSettings.XIAOMI + ".SettingsBroadcastReceiver");

    /** A picture value: its name for the slider, its getter and setter on PictureSettingsManager. */
    static final class Level {
        final String key, get, set;
        final int label;

        Level(String key, int label, String get, String set) {
            this.key = key;
            this.label = label;
            this.get = get;
            this.set = set;
        }
    }

    static final Level BACKLIGHT = new Level("backlight", R.string.hub_backlight, "getBacklight", "setBacklight");
    static final Level[] LEVELS = {
            BACKLIGHT,
            new Level("brightness", R.string.hub_brightness, "getIntensity", "setIntensity"),
            new Level("contrast", R.string.hub_contrast, "getContrast", "setContrast"),
            new Level("saturation", R.string.hub_saturation, "getSaturation", "setSaturation"),
            new Level("sharpness", R.string.hub_sharpness, "getSharpness", "setSharpness"),
    };
    /** Xiaomi's colour temperature constants, in the order its list may give them; 3 is the owner's own (Custom). */
    static final int TEMP_CUSTOM = 3;

    private TvControls() {
    }

    // ---- picture ----

    /** Xiaomi's PictureSettingsManager, or null where the TV has none. */
    static Object picture() {
        try {
            return api().getMethod("getInstance").invoke(null);
        } catch (Throwable notThere) {
            return null;
        }
    }

    /** The middleware's public class: its methods are called through it, not through the hidden implementation's. */
    private static Class<?> api() throws ClassNotFoundException {
        return Class.forName("mitv.display.PictureSettingsManager");
    }

    /** The value now, or -1 when it cannot be read. */
    static int get(Level level) {
        try {
            Object pm = picture();
            if (pm == null) return -1;
            return (Integer) api().getMethod(level.get).invoke(pm);
        } catch (Throwable e) {
            return -1;
        }
    }

    static boolean set(Level level, int value) {
        try {
            Object pm = picture();
            if (pm == null) return false;
            Object ok = api().getMethod(level.set, int.class).invoke(pm, value);
            return !(ok instanceof Boolean) || (Boolean) ok;
        } catch (Throwable e) {
            Log.w(TAG, level.set + " failed: " + e);
            return false;
        }
    }

    /** {min, max} for the level: the backlight's from the TV's PQ table, 0-100 for the rest. */
    static int[] range(Level level) {
        if (level != BACKLIGHT) return new int[]{0, 100};
        try {
            Class<?> cm = Class.forName("mitv.common.ConfigurationManager");
            Object config = cm.getMethod("getInstance").invoke(null);
            float[][] pq = (float[][]) cm.getMethod("getPQRange").invoke(config);
            if (pq != null && pq.length > 0 && pq[pq.length - 1].length >= 2) {
                int min = (int) pq[pq.length - 1][0], max = (int) pq[pq.length - 1][1];
                if (max > min) return new int[]{min, max};
            }
        } catch (Throwable notThere) {
            // the usual range
        }
        return new int[]{0, 100};
    }

    /** The colour temperatures the TV offers (Xiaomi's constants), or an empty list. */
    static int[] colorTemps() {
        try {
            Class<?> cm = Class.forName("mitv.common.ConfigurationManager");
            Object config = cm.getMethod("getInstance").invoke(null);
            int[] temps = (int[]) cm.getMethod("queryAllColorTempModes").invoke(config);
            return temps != null ? temps : new int[0];
        } catch (Throwable notThere) {
            return new int[0];
        }
    }

    static int colorTemp() {
        try {
            Object pm = picture();
            return pm == null ? -1 : (Integer) api().getMethod("getColorTemp").invoke(pm);
        } catch (Throwable e) {
            return -1;
        }
    }

    static boolean setColorTemp(int temp) {
        try {
            Object pm = picture();
            if (pm == null) return false;
            Object ok = api().getMethod("setColorTemp", int.class).invoke(pm, temp);
            return !(ok instanceof Boolean) || (Boolean) ok;
        } catch (Throwable e) {
            Log.w(TAG, "setColorTemp failed: " + e);
            return false;
        }
    }

    /** A colour temperature's name, as Xiaomi's list calls it. */
    static String tempName(Context ctx, int temp) {
        int[] names = {R.string.temp_cold, R.string.temp_standard, R.string.temp_warm, R.string.temp_custom,
                R.string.temp_cooler, R.string.temp_warmer, R.string.temp_d50, R.string.temp_d63, R.string.temp_native};
        return temp >= 0 && temp < names.length ? ctx.getString(names[temp]) : String.valueOf(temp);
    }

    /** Eye protection on or off, or null where it cannot be read. */
    static Boolean eyeProtection() {
        try {
            Object pm = picture();
            return pm == null ? null : (Boolean) api().getMethod("isEyeProtectionModeEnabled").invoke(pm);
        } catch (Throwable e) {
            return null;
        }
    }

    static void setEyeProtection(Context ctx, boolean on) {
        ctx.sendBroadcast(new Intent(NativeSettings.XIAOMI + ".eye_protect").setComponent(RECEIVER)
                .addFlags(Intent.FLAG_RECEIVER_FOREGROUND).putExtra("op", on ? 1 : 0));
    }

    // ---- sound ----

    static boolean keyTones(Context ctx) {
        return NativeSettings.system(ctx, Settings.System.SOUND_EFFECTS_ENABLED, 1) == 1;
    }

    static boolean setKeyTones(Context ctx, boolean on) {
        try {
            Settings.System.putInt(ctx.getContentResolver(), Settings.System.SOUND_EFFECTS_ENABLED, on ? 1 : 0);
            AudioManager audio = ctx.getSystemService(AudioManager.class);
            if (audio != null) {
                if (on) audio.loadSoundEffects();
                else audio.unloadSoundEffects();
            }
            return true;
        } catch (RuntimeException e) {   // SecurityException without WRITE_SECURE_SETTINGS
            Log.w(TAG, "Key tones: " + e);
            return false;
        }
    }

    // ---- system ----

    /** Whether the launcher may write Global and Secure settings (adb shell pm grant ... WRITE_SECURE_SETTINGS). */
    static boolean canWriteSettings(Context ctx) {
        return ctx.checkSelfPermission(android.Manifest.permission.WRITE_SECURE_SETTINGS)
                == android.content.pm.PackageManager.PERMISSION_GRANTED;
    }

    static boolean global(Context ctx, String key, int def) {
        try {
            return Settings.Global.getInt(ctx.getContentResolver(), key, def) == 1;
        } catch (RuntimeException e) {
            return def == 1;
        }
    }

    static boolean setGlobal(Context ctx, String key, boolean on) {
        try {
            return Settings.Global.putInt(ctx.getContentResolver(), key, on ? 1 : 0);
        } catch (RuntimeException e) {
            Log.w(TAG, key + ": " + e);
            return false;
        }
    }

    static boolean time24(Context ctx) {
        return DateFormat.is24HourFormat(ctx);
    }

    static boolean setTime24(Context ctx, boolean on) {
        try {
            return Settings.System.putString(ctx.getContentResolver(), Settings.System.TIME_12_24, on ? "24" : "12");
        } catch (RuntimeException e) {
            Log.w(TAG, "time_12_24: " + e);
            return false;
        }
    }
}

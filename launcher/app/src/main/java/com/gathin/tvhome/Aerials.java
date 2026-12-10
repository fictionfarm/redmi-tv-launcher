package com.gathin.tvhome;

import android.content.Context;
import android.content.Intent;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.regex.Pattern;

/**
 * The aerial screensaver's videos: {@code aerials/} in the theme folder (Config.dir), named like a wallpaper
 * collection in {@code aerials/captions.txt} ("file&lt;TAB&gt;place", or "file&lt;TAB&gt;place|detail"). Files
 * starting with a dot are left out, so a copy can arrive as {@code .name.part} and be renamed when complete.
 */
final class Aerials {
    static final String DIR = "aerials";
    static final String AERIAL = "aerial";
    static final String CLOCK = "clock";
    private static final Pattern VIDEO = Pattern.compile("[^/]+\\.(mp4|m4v|mkv|mov|ts)", Pattern.CASE_INSENSITIVE);

    private Aerials() { }

    static File folder(Context ctx) {
        File dir = Config.dir(ctx);
        return dir == null ? null : new File(dir, DIR);
    }

    /** A file name the screen saver plays (MediaImports offers only these). */
    static boolean playable(String name) {
        return name != null && !name.startsWith(".") && VIDEO.matcher(name).matches();
    }

    static List<File> clips(Context ctx) {
        File folder = folder(ctx);
        File[] files = folder == null ? null : folder.listFiles();
        List<File> clips = new ArrayList<>();
        if (files != null) {
            for (File f : files) {
                String name = f.getName();
                if (f.isFile() && f.length() > 0 && playable(name)) clips.add(f);
            }
        }
        Collections.sort(clips);
        return clips;
    }

    /** The kind chosen in Settings > Screen Saver: aerial unless the clock was picked. */
    static String kind(Context ctx) {
        String kind = ctx.getSharedPreferences(Config.SETTINGS_NAME, Context.MODE_PRIVATE)
                .getString(Config.SCREENSAVER_KEY, AERIAL);
        return CLOCK.equals(kind) ? CLOCK : AERIAL;
    }

    /** The screensaver to start: the aerials when chosen and there are any, otherwise the clock. */
    static Intent screensaver(Context ctx) {
        boolean aerial = AERIAL.equals(kind(ctx)) && !clips(ctx).isEmpty();
        return new Intent(ctx, aerial ? AerialActivity.class : ClockActivity.class);
    }
}

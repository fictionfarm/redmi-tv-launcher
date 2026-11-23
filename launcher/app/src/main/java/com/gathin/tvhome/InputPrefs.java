package com.gathin.tvhome;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/**
 * Names and hidden ports chosen in Settings > Inputs (SettingsCenterActivity), kept in this launcher's own
 * preferences rather than the TV's Settings.Secure, which a launcher may not write. Keyed by the port's input id
 * (".../HW6"): a CEC device on that port (a PS5) shows the port's name, and hiding the port hides it too, so the
 * choice holds while the device sleeps or drops off the CEC bus. Home's Inputs menu reads both.
 */
final class InputPrefs {
    private static final String FILE = "input_prefs";
    private static final String LABEL = "label:";
    private static final String HIDDEN = "hidden";

    private InputPrefs() {
    }

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    /** The name given to this input, or null when it keeps the TV's. */
    static String label(Context context, String inputId) {
        if (inputId == null) return null;
        String value = prefs(context).getString(LABEL + inputId, null);
        return value == null || value.trim().isEmpty() ? null : value.trim();
    }

    /** Saves a name for the input; null or blank goes back to the TV's own. */
    static void setLabel(Context context, String inputId, String label) {
        SharedPreferences.Editor e = prefs(context).edit();
        if (label == null || label.trim().isEmpty()) e.remove(LABEL + inputId);
        else e.putString(LABEL + inputId, label.trim());
        e.apply();
    }

    static boolean hidden(Context context, String inputId) {
        return inputId != null && prefs(context).getStringSet(HIDDEN, Collections.emptySet()).contains(inputId);
    }

    static void setHidden(Context context, String inputId, boolean hidden) {
        // getStringSet's set must not be changed in place.
        Set<String> set = new HashSet<>(prefs(context).getStringSet(HIDDEN, Collections.emptySet()));
        if (hidden) set.add(inputId);
        else set.remove(inputId);
        prefs(context).edit().putStringSet(HIDDEN, set).apply();
    }
}

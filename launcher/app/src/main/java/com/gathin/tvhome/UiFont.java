package com.gathin.tvhome;

import android.app.Activity;
import android.content.Context;
import android.content.res.Resources;
import android.graphics.Typeface;
import android.util.AttributeSet;
import android.util.Log;
import android.util.TypedValue;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.TextClock;
import android.widget.TextView;

import java.io.File;

/**
 * The typeface behind one of the font_* strings in res/values/fonts.xml, for views built in code. The string
 * points at a bundled font, or, in locales Outfit can't draw (values-vi), names a system family (#833).
 *
 * ui_font (a theme's config.json) names a font family the TV already has under /system/fonts, such as MiSans on
 * Xiaomi TVs: its Regular, Medium and Semibold files then draw all of the launcher's text in place of Outfit, so
 * Latin and Chinese come from one design instead of Outfit beside the system's Chinese fallback (which this TV maps
 * to MiSans Medium even for regular text). Nothing is bundled or copied: the files are read where they are. Views
 * from layouts get it through a LayoutInflater factory (install), views built in code through get().
 */
final class UiFont {
    private static final String TAG = "TvHome";
    private UiFont() {}

    /** ui_font's regular, medium and semibold faces, or null to keep the bundled fonts. */
    private static Typeface[] family;
    private static boolean configured;

    static Typeface get(Context context, int fontString) {
        ensureConfigured(context);
        if (family != null) return family[fontString == R.string.font_medium ? 1 : 0];
        Resources res = context.getResources();
        TypedValue value = new TypedValue();
        res.getValue(fontString, value, true);
        String name = String.valueOf(value.string);
        if (name.startsWith("res/")) return res.getFont(value.resourceId);
        return Typeface.create(name, Typeface.NORMAL);
    }

    /** True when ui_font replaced the bundled fonts. */
    static boolean active(Context context) {
        ensureConfigured(context);
        return family != null;
    }

    /**
     * Loads ui_font's faces: name-Regular, name-Medium and name-Semibold, .otf or .ttf, under /system/fonts. A name
     * with anything but letters, digits, '_' and '-' is ignored, and without a Regular file the bundled fonts stay.
     */
    static synchronized void configure(String name) {
        configured = true;
        family = null;
        if (name == null || name.isEmpty() || !plain(name)) return;
        Typeface regular = load(name, "Regular", 400);
        if (regular == null) {
            Log.w(TAG, "ui_font " + name + ": no " + name + "-Regular under /system/fonts, keeping the bundled fonts");
            return;
        }
        Typeface medium = load(name, "Medium", 500);
        Typeface semibold = load(name, "Semibold", 600);
        if (medium == null) medium = regular;
        family = new Typeface[]{regular, medium, semibold != null ? semibold : medium};
    }

    /** Puts the factory on an Activity's inflater, before its setContentView. */
    static void install(Activity activity) {
        install(activity, activity.getLayoutInflater());
    }

    /** The same for another inflater (Control Center's, from a service). A no-op when ui_font is off. */
    static void install(Context context, LayoutInflater inflater) {
        ensureConfigured(context);
        if (family == null || inflater.getFactory() != null) return;
        inflater.setFactory2(FACTORY);
    }

    /** ui_font's face for this text view's current weight: semibold from 600 or bold, medium from 500, else regular. */
    static void restyle(TextView view) {
        if (family == null) return;
        Typeface t = view.getTypeface();
        int weight = t == null ? 400 : t.getWeight();
        if (t != null && t.isBold()) weight = Math.max(weight, 700);
        view.setTypeface(family[weight >= 600 ? 2 : weight >= 500 ? 1 : 0]);
    }

    private static void ensureConfigured(Context context) {
        if (!configured) configure(Config.load(context.getApplicationContext()).uiFont);
    }

    private static boolean plain(String name) {
        if (name.length() > 40) return false;
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (!(c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c >= '0' && c <= '9' || c == '_' || c == '-')) return false;
        }
        return true;
    }

    private static Typeface load(String name, String style, int weight) {
        for (String ext : new String[]{".otf", ".ttf"}) {
            File f = new File("/system/fonts", name + "-" + style + ext);
            if (!f.canRead()) continue;
            try {
                Typeface t = new Typeface.Builder(f).setWeight(weight).setItalic(false).build();
                if (t != null && t != Typeface.DEFAULT) return t;
            } catch (RuntimeException e) {
                Log.w(TAG, "ui_font: cannot read " + f + ": " + e);
            }
        }
        return null;
    }

    /** Builds the layouts' TextViews and TextClocks itself, then gives them ui_font at the weight their XML asked for. */
    private static final LayoutInflater.Factory2 FACTORY = new LayoutInflater.Factory2() {
        @Override
        public View onCreateView(View parent, String name, Context context, AttributeSet attrs) {
            TextView view;
            if ("TextView".equals(name)) view = new TextView(context, attrs);
            else if ("TextClock".equals(name)) view = new TextClock(context, attrs);
            else return null;
            restyle(view);
            return view;
        }

        @Override
        public View onCreateView(String name, Context context, AttributeSet attrs) {
            return onCreateView(null, name, context, attrs);
        }
    };
}

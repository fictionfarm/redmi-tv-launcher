package com.gathin.tvhome;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.text.format.DateFormat;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextClock;

import java.util.Locale;

/**
 * status_pill: the date and time at the top right, in a capsule of the dock band's own dark glass and rim, as tvOS 26
 * keeps its clock there. Two TextClocks, so it runs no timer of its own; ClockRefresh covers it before Android 12 and
 * ClockFormat gives it the theme's 12 or 24 hours like the other clocks.
 */
final class StatusPill {
    private StatusPill() {
    }

    static LinearLayout create(Context ctx, float density, int dockOpacity) {
        LinearLayout pill = new LinearLayout(ctx);
        pill.setOrientation(LinearLayout.HORIZONTAL);
        pill.setGravity(Gravity.CENTER_VERTICAL);
        pill.setPadding(dp(18, density), dp(8, density), dp(18, density), dp(8, density));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(40, density));   // more than half its height: a capsule
        bg.setColor(DockDecoration.glassFill(dockOpacity));
        bg.setStroke(Math.max(1, Math.round(density)), DockDecoration.glassRim(dockOpacity));
        pill.setBackground(bg);
        pill.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        // The date and the time are separate texts on one capsule: no offscreen buffer when the pill fades.
        pill.forceHasOverlappingRendering(false);

        // "11月23日周日" in Chinese, "Sun 23 Nov" in English: the locale's own short order for those fields.
        String datePattern = DateFormat.getBestDateTimePattern(Locale.getDefault(), "MMMdEEE");
        TextClock date = clock(ctx, datePattern, datePattern, 16, 0xB3FFFFFF, R.string.font_regular);
        date.setLetterSpacing(0.02f);
        pill.addView(date);

        TextClock time = clock(ctx, "h:mm", "HH:mm", 18, 0xFFFFFFFF, R.string.font_medium);
        time.setFontFeatureSettings("tnum");
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = dp(12, density);
        pill.addView(time, lp);
        return pill;
    }

    private static TextClock clock(Context ctx, String format12, String format24, int sp, int color, int font) {
        TextClock c = new TextClock(ctx);
        c.setFormat12Hour(format12);
        c.setFormat24Hour(format24);
        c.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        c.setTextColor(color);
        c.setTypeface(UiFont.get(ctx, font));
        c.setIncludeFontPadding(false);
        c.setSingleLine(true);
        return c;
    }

    private static int dp(int v, float density) {
        return Math.round(v * density);
    }
}

package com.gathin.tvhome;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.text.TextPaint;
import android.text.TextUtils;
import android.text.format.DateFormat;
import android.view.View;

import java.util.Calendar;
import java.util.Locale;

/**
 * weather: a glass card under the status pill, or the lower part of the pill's own card (weather_position top_right,
 * under a hairline below the date and time). The sky as an animated line icon (the sun's rays turn, clouds drift,
 * rain and snow fall, lightning flickers), the temperature now and the sky in a word; today's temperature as a line
 * from midnight to midnight, the hours gone dimmer, a dot at the hour now and the day's high and low written where
 * they fall; and PM2.5 with its grade and the city's rank among Weather.CITIES. One view that draws all of it; the
 * icon asks for a new frame about 24 times a second while the card is on screen and animations are on, and for
 * none otherwise.
 */
final class WeatherCard extends View {
    private static final long FRAME_MS = 42;

    private final float dp;
    private final boolean animate;
    private Weather.Report report;
    /** A hairline along the top: the card goes on under the date and time (weather_position top_right). */
    private boolean rule;

    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint big = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint text = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint small = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint tiny = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final Path line = new Path();
    private final Path area = new Path();
    private final Path cloud = new Path();
    private final Path shape = new Path();
    private final Path bite = new Path();
    private final RectF box = new RectF();
    private float cloudFor = -1f;
    private float[] xs = new float[0], ys = new float[0];
    private LinearGradient areaShader;
    private float areaTop = -1f, areaBottom = -1f;

    WeatherCard(Context ctx, boolean animate) {
        super(ctx);
        dp = ctx.getResources().getDisplayMetrics().density;
        this.animate = animate;
        float sp = ctx.getResources().getDisplayMetrics().scaledDensity;
        Typeface medium = UiFont.get(ctx, R.string.font_medium), regular = UiFont.get(ctx, R.string.font_regular);
        big.setTypeface(medium);
        big.setTextSize(40 * sp);
        big.setColor(0xFFFFFFFF);
        text.setTypeface(medium);
        text.setTextSize(16 * sp);
        text.setColor(0xF2FFFFFF);
        small.setTypeface(regular);
        small.setTextSize(13.5f * sp);
        small.setColor(0xB3FFFFFF);
        tiny.setTypeface(regular);
        tiny.setTextSize(11.5f * sp);
        tiny.setColor(0x80FFFFFF);
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeCap(Paint.Cap.ROUND);
        stroke.setStrokeJoin(Paint.Join.ROUND);
        stroke.setColor(0xFFFFFFFF);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        setWillNotDraw(false);
    }

    void setReport(Weather.Report r) {
        report = r;
        xs = new float[0];
        setVisibility(r != null && r.hasWeather() ? VISIBLE : GONE);
        invalidate();
    }

    Weather.Report report() {
        return report;
    }

    void setRule(boolean on) {
        rule = on;
        invalidate();
    }

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        setMeasuredDimension(Math.round(252 * dp), Math.round(190 * dp));
    }

    @Override
    protected void onDraw(Canvas canvas) {
        Weather.Report r = report;
        if (r == null || !r.hasWeather()) return;
        float w = getWidth(), pad = 18 * dp;
        long t = SystemClock.uptimeMillis();
        if (rule) {
            fill.setStyle(Paint.Style.FILL);
            fill.setColor(0x29FFFFFF);
            canvas.drawRect(pad, 0f, w - pad, Math.max(1f, Math.round(dp / 2f)), fill);
        }

        // Row 1: icon, temperature, the sky and the place.
        float iconSize = 50 * dp, top = 14 * dp;
        drawIcon(canvas, pad + iconSize / 2f, top + iconSize / 2f, iconSize, animate ? t : 0L, r.code, r.day);
        String temp = Math.round(r.now) + "°";
        float base = top + iconSize / 2f + big.getTextSize() * 0.36f;
        canvas.drawText(temp, pad + iconSize + 12 * dp, base, big);
        String sky = getContext().getString(Weather.skyWord(r.code));
        text.setTextAlign(Paint.Align.RIGHT);
        small.setTextAlign(Paint.Align.RIGHT);
        canvas.drawText(sky, w - pad, top + 20 * dp, text);
        // The day's high and low are on the line below, where they fall.
        if (!TextUtils.isEmpty(r.place)) canvas.drawText(r.place, w - pad, top + 42 * dp, small);
        text.setTextAlign(Paint.Align.LEFT);
        small.setTextAlign(Paint.Align.LEFT);

        // Row 2: today's temperature.
        float chartTop = top + iconSize + 22 * dp, chartBottom = chartTop + 44 * dp;
        drawTrend(canvas, r, pad + 4 * dp, w - pad - 4 * dp, chartTop, chartBottom);

        // Row 3: the air.
        float airBase = getHeight() - 15 * dp;
        if (!Float.isNaN(r.pm25)) {
            int grade = Weather.pmGrade(r.pm25);
            fill.setStyle(Paint.Style.FILL);
            fill.setColor(Weather.pmColor(grade));
            canvas.drawCircle(pad + 4 * dp, airBase - 5 * dp, 4 * dp, fill);
            String air = getContext().getString(R.string.weather_pm, Math.round(r.pm25),
                    getContext().getString(Weather.pmWord(grade)));
            canvas.drawText(air, pad + 14 * dp, airBase, text);
            if (r.rank > 0 && r.rankOf > 1) {
                // Right-aligned after it; smaller, or left out, where a long grade leaves no room.
                String rank = getContext().getString(R.string.weather_rank, r.rankOf, r.rank);
                float room = w - pad - (pad + 14 * dp + text.measureText(air) + 10 * dp);
                TextPaint p = small.measureText(rank) <= room ? small : tiny.measureText(rank) <= room ? tiny : null;
                if (p != null) {
                    p.setTextAlign(Paint.Align.RIGHT);
                    canvas.drawText(rank, w - pad, airBase, p);
                    p.setTextAlign(Paint.Align.LEFT);
                }
            }
        } else {
            canvas.drawText(getContext().getString(R.string.weather_no_air), pad, airBase, small);
        }
        if (System.currentTimeMillis() - r.fetchedAt > 3 * Weather.REFRESH_MS) {
            // An old answer (the network has been away): say when it is from.
            tiny.setTextAlign(Paint.Align.RIGHT);
            String when = DateFormat.getTimeFormat(getContext()).format(new java.util.Date(r.fetchedAt));
            canvas.drawText(getContext().getString(R.string.weather_as_of, when), w - pad, top + 2 * dp + tiny.getTextSize(), tiny);
            tiny.setTextAlign(Paint.Align.LEFT);
        }

        if (animate && isShown() && seen()) postInvalidateDelayed(FRAME_MS);
    }

    /** Not faded out, nor its column (Home fades the column with the status pill). */
    private boolean seen() {
        for (View v = this; v != null; v = v.getParent() instanceof View ? (View) v.getParent() : null) {
            if (v.getAlpha() <= 0f) return false;
        }
        return true;
    }

    private void drawTrend(Canvas canvas, Weather.Report r, float left, float right, float top, float bottom) {
        float[] h = r.hourly;
        int n = h.length;
        if (n < 2) return;
        float min = Float.MAX_VALUE, max = -Float.MAX_VALUE;
        int minAt = 0, maxAt = 0;
        for (int i = 0; i < n; i++) {
            if (Float.isNaN(h[i])) continue;
            if (h[i] < min) { min = h[i]; minAt = i; }
            if (h[i] > max) { max = h[i]; maxAt = i; }
        }
        if (min == Float.MAX_VALUE) return;
        float span = Math.max(2f, max - min);
        float labelRoom = tiny.getTextSize() + 3 * dp;
        float y0 = top + labelRoom, y1 = bottom - labelRoom * 0.4f;
        if (xs.length != n) {
            xs = new float[n];
            ys = new float[n];
        }
        float last = Float.isNaN(h[0]) ? min : h[0];
        for (int i = 0; i < n; i++) {
            float v = Float.isNaN(h[i]) ? last : h[i];
            last = v;
            xs[i] = left + (right - left) * i / (n - 1f);
            ys[i] = y1 - (y1 - y0) * (v - min) / span - (span > max - min ? (y1 - y0) * (span - (max - min)) / span / 2f : 0f);
        }
        line.rewind();
        line.moveTo(xs[0], ys[0]);
        for (int i = 0; i < n - 1; i++) {
            // Catmull-Rom through the hours, as cubic curves.
            float x0 = xs[Math.max(0, i - 1)], yA = ys[Math.max(0, i - 1)];
            float x3 = xs[Math.min(n - 1, i + 2)], yD = ys[Math.min(n - 1, i + 2)];
            line.cubicTo(xs[i] + (xs[i + 1] - x0) / 6f, ys[i] + (ys[i + 1] - yA) / 6f,
                    xs[i + 1] - (x3 - xs[i]) / 6f, ys[i + 1] - (yD - ys[i]) / 6f, xs[i + 1], ys[i + 1]);
        }
        area.rewind();
        area.addPath(line);
        area.lineTo(xs[n - 1], bottom);
        area.lineTo(xs[0], bottom);
        area.close();
        if (areaShader == null || areaTop != y0 || areaBottom != bottom) {
            areaShader = new LinearGradient(0, y0, 0, bottom, 0x30FFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP);
            areaTop = y0;
            areaBottom = bottom;
        }
        fill.setStyle(Paint.Style.FILL);
        fill.setShader(areaShader);
        canvas.drawPath(area, fill);
        fill.setShader(null);

        // The hour now: the line before it dimmer, a dot on it.
        Calendar clock = Calendar.getInstance();
        int hour = clock.get(Calendar.HOUR_OF_DAY);
        float nowX = left + (right - left) * Math.min(n - 1, hour + clock.get(Calendar.MINUTE) / 60f) / (n - 1f);
        stroke.setStrokeWidth(2.2f * dp);
        canvas.save();
        canvas.clipRect(left - 4 * dp, top, nowX, bottom + 4 * dp);
        stroke.setColor(0x73FFFFFF);
        canvas.drawPath(line, stroke);
        canvas.restore();
        canvas.save();
        canvas.clipRect(nowX, top, right + 4 * dp, bottom + 4 * dp);
        stroke.setColor(0xF2FFFFFF);
        canvas.drawPath(line, stroke);
        canvas.restore();
        int at = Math.max(0, Math.min(n - 1, hour));
        float nowY = ys[at];
        if (at + 1 < n) nowY += (ys[at + 1] - ys[at]) * ((nowX - xs[at]) / Math.max(1f, xs[at + 1] - xs[at]));
        fill.setColor(0xFFFFFFFF);
        canvas.drawCircle(nowX, nowY, 4.2f * dp, fill);
        fill.setColor(0x40FFFFFF);
        canvas.drawCircle(nowX, nowY, 8f * dp, fill);

        // The high and low where they fall, and three hours under the line.
        small.setTextAlign(Paint.Align.CENTER);
        tiny.setTextAlign(Paint.Align.CENTER);
        float hx = Math.max(left + 10 * dp, Math.min(right - 10 * dp, xs[maxAt]));
        canvas.drawText(Math.round(max) + "°", hx, ys[maxAt] - 6 * dp, tiny);
        float lx = Math.max(left + 10 * dp, Math.min(right - 10 * dp, xs[minAt]));
        canvas.drawText(Math.round(min) + "°", lx, ys[minAt] + tiny.getTextSize() + 5 * dp, tiny);
        for (int hr : new int[]{6, 12, 18}) {
            if (hr >= n) continue;
            canvas.drawText(getContext().getString(R.string.weather_hour, hr), xs[hr], bottom + tiny.getTextSize() + 6 * dp, tiny);
        }
        small.setTextAlign(Paint.Align.LEFT);
        tiny.setTextAlign(Paint.Align.LEFT);
    }

    // ---- the icon ----

    private static final int SUN = 0, PARTLY = 1, CLOUD = 2, FOG = 3, RAIN = 4, SNOW = 5, THUNDER = 6;

    static int kind(int code) {
        if (code == 0) return SUN;
        if (code == 1 || code == 2) return PARTLY;
        if (code == 3) return CLOUD;
        if (code == 45 || code == 48) return FOG;
        if (code >= 51 && code <= 67 || code >= 80 && code <= 82) return RAIN;
        if (code >= 71 && code <= 77 || code == 85 || code == 86) return SNOW;
        if (code >= 95) return THUNDER;
        return CLOUD;
    }

    /** Draws the sky's icon in a square of side s around (cx, cy); t is the clock in ms, 0 for a still icon. */
    void drawIcon(Canvas c, float cx, float cy, float s, long t, int code, boolean day) {
        stroke.setColor(0xFFFFFFFF);
        stroke.setStrokeWidth(Math.max(1.5f, s * 0.058f));
        stroke.setAlpha(255);
        int kind = kind(code);
        switch (kind) {
            case SUN:
                if (day) sun(c, cx, cy, s, t); else moon(c, cx, cy, s, t, true);
                break;
            case PARTLY: {
                float ox = cx + s * 0.06f, oy = cy + s * 0.1f;
                cloudPath(s * 0.82f);
                float drift = t == 0 ? 0f : (float) Math.sin(t / 3200.0 * Math.PI) * s * 0.025f;
                c.save();
                shape.rewind();
                shape.addPath(cloud, ox + drift, oy);
                c.clipOutPath(shape);
                if (day) sun(c, cx - s * 0.16f, cy - s * 0.12f, s * 0.78f, t); else moon(c, cx - s * 0.14f, cy - s * 0.12f, s * 0.78f, t, false);
                c.restore();
                c.save();
                c.translate(ox + drift, oy);
                c.drawPath(cloud, stroke);
                c.restore();
                break;
            }
            case CLOUD:
            case FOG:
            case RAIN:
            case SNOW:
            case THUNDER: {
                boolean below = kind == RAIN || kind == SNOW || kind == THUNDER;
                float cs = kind == FOG ? s * 0.78f : s * 0.92f;
                cloudPath(cs);
                float drift = t == 0 ? 0f : (float) Math.sin(t / 3000.0 * Math.PI) * s * 0.03f;
                float oy = below ? cy - s * 0.12f : kind == FOG ? cy - s * 0.14f : cy;
                c.save();
                c.translate(cx + drift, oy);
                c.drawPath(cloud, stroke);
                c.restore();
                if (kind == RAIN) rain(c, cx, cy, s, t);
                else if (kind == SNOW) snow(c, cx, cy, s, t);
                else if (kind == THUNDER) bolt(c, cx, cy, s, t);
                else if (kind == FOG) fog(c, cx, cy, s, t);
                break;
            }
            default:
                break;
        }
        stroke.setAlpha(255);
    }

    private void sun(Canvas c, float cx, float cy, float s, long t) {
        float r = s * 0.19f;
        c.drawCircle(cx, cy, r, stroke);
        double turn = t == 0 ? 0 : (t % 24000L) / 24000.0 * 2 * Math.PI;
        float pulse = t == 0 ? 0f : (float) Math.sin(t / 1600.0 * Math.PI) * s * 0.015f;
        for (int i = 0; i < 8; i++) {
            double a = turn + i * Math.PI / 4;
            float r0 = s * 0.29f, r1 = s * 0.4f + pulse;
            c.drawLine(cx + (float) Math.cos(a) * r0, cy + (float) Math.sin(a) * r0,
                    cx + (float) Math.cos(a) * r1, cy + (float) Math.sin(a) * r1, stroke);
        }
    }

    private void moon(Canvas c, float cx, float cy, float s, long t, boolean stars) {
        shape.rewind();
        float r = s * 0.27f;
        shape.addCircle(cx, cy, r, Path.Direction.CW);
        bite.rewind();
        bite.addCircle(cx + r * 0.55f, cy - r * 0.45f, r * 0.82f, Path.Direction.CW);
        shape.op(bite, Path.Op.DIFFERENCE);
        c.drawPath(shape, stroke);
        if (!stars) return;
        for (int i = 0; i < 2; i++) {
            float phase = t == 0 ? 1f : (float) (0.5 + 0.5 * Math.sin(t / 900.0 + i * 2.1));
            stroke.setAlpha(Math.round(255 * (0.35f + 0.65f * phase)));
            float sx = cx + s * (i == 0 ? 0.3f : 0.18f), sy = cy - s * (i == 0 ? 0.24f : 0.38f), k = s * (i == 0 ? 0.07f : 0.05f);
            c.drawLine(sx - k, sy, sx + k, sy, stroke);
            c.drawLine(sx, sy - k, sx, sy + k, stroke);
        }
        stroke.setAlpha(255);
    }

    /** A cloud of width about 0.8 of s, centred on the origin, as one outline (cached per size). */
    private void cloudPath(float s) {
        if (cloudFor == s) return;
        cloudFor = s;
        cloud.rewind();
        Path p = new Path();
        p.addRoundRect(new RectF(-s * 0.4f, -s * 0.02f, s * 0.4f, s * 0.2f), s * 0.11f, s * 0.11f, Path.Direction.CW);
        Path a = new Path();
        a.addCircle(-s * 0.17f, -s * 0.02f, s * 0.15f, Path.Direction.CW);
        p.op(a, Path.Op.UNION);
        Path b = new Path();
        b.addCircle(s * 0.06f, -s * 0.1f, s * 0.21f, Path.Direction.CW);
        p.op(b, Path.Op.UNION);
        Path d = new Path();
        d.addCircle(s * 0.26f, s * 0.04f, s * 0.12f, Path.Direction.CW);
        p.op(d, Path.Op.UNION);
        cloud.set(p);
    }

    private void rain(Canvas c, float cx, float cy, float s, long t) {
        for (int i = 0; i < 3; i++) {
            float phase = t == 0 ? 0.4f : ((t + i * 330L) % 1000L) / 1000f;
            float x = cx + s * (-0.2f + i * 0.2f), y = cy + s * 0.18f + phase * s * 0.2f;
            stroke.setAlpha(Math.round(255 * Math.min(1f, (1f - phase) * 1.6f)));
            c.drawLine(x, y, x - s * 0.04f, y + s * 0.11f, stroke);
        }
        stroke.setAlpha(255);
    }

    private void snow(Canvas c, float cx, float cy, float s, long t) {
        fill.setStyle(Paint.Style.FILL);
        for (int i = 0; i < 3; i++) {
            float phase = t == 0 ? 0.4f : ((t + i * 800L) % 2400L) / 2400f;
            float x = cx + s * (-0.2f + i * 0.2f) + (float) Math.sin(phase * Math.PI * 2 + i) * s * 0.03f;
            float y = cy + s * 0.2f + phase * s * 0.22f;
            fill.setColor(0xFFFFFFFF);
            fill.setAlpha(Math.round(255 * Math.min(1f, (1f - phase) * 1.8f)));
            c.drawCircle(x, y, s * 0.04f, fill);
        }
        fill.setAlpha(255);
    }

    private void bolt(Canvas c, float cx, float cy, float s, long t) {
        long k = t == 0 ? 1000 : t % 3200L;
        float a = k < 120 ? 1f : k < 220 ? 0.45f : k < 320 ? 1f : 0.55f;
        stroke.setAlpha(Math.round(255 * a));
        shape.rewind();
        shape.moveTo(cx + s * 0.04f, cy + s * 0.1f);
        shape.lineTo(cx - s * 0.08f, cy + s * 0.28f);
        shape.lineTo(cx + s * 0.04f, cy + s * 0.28f);
        shape.lineTo(cx - s * 0.06f, cy + s * 0.46f);
        c.drawPath(shape, stroke);
        stroke.setAlpha(255);
    }

    private void fog(Canvas c, float cx, float cy, float s, long t) {
        float[] len = {0.5f, 0.36f, 0.44f};
        for (int i = 0; i < 3; i++) {
            float slide = t == 0 ? 0f : (float) Math.sin(t / 2200.0 * Math.PI + i * 1.7) * s * 0.06f;
            float y = cy + s * (0.16f + i * 0.12f), half = s * len[i] / 2f;
            stroke.setAlpha(i == 1 ? 200 : 255);
            c.drawLine(cx - half + slide, y, cx + half + slide, y, stroke);
        }
        stroke.setAlpha(255);
    }

    static String debug(Weather.Report r) {
        return r == null ? "none" : String.format(Locale.ROOT, "%s %.1f° code %d pm %.0f rank %d/%d", r.place, r.now,
                r.code, r.pm25, r.rank, r.rankOf);
    }
}

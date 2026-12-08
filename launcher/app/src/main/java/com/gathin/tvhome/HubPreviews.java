package com.gathin.tvhome;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Camera;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.SystemClock;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.ViewTreeObserver;
import android.widget.FrameLayout;
import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * The pictures in SettingsHubActivity's comparisons. Each is a window onto Home's wallpaper (Backdrop), as sharp as
 * Home shows it, at the place it is on screen, so the glass drawn over it is the real glass over the real picture: a
 * glass chip in a given material and edge (GlassChoice), or three small tiles showing a focus style moving
 * (MotionChoice).
 */
final class HubPreviews {
    private HubPreviews() {
    }

    /** The wallpaper behind, as Home shows it, kept in place on screen while the page scrolls. */
    abstract static class Window extends FrameLayout {
        private final Matrix matrix = new Matrix();
        private final Paint picture = new Paint(Paint.FILTER_BITMAP_FLAG);
        private final int[] loc = new int[2];
        private final int[] drawnAt = new int[2];
        final float density;
        private final ViewTreeObserver.OnPreDrawListener moved = () -> {
            getLocationOnScreen(loc);
            if (loc[0] != drawnAt[0] || loc[1] != drawnAt[1]) invalidate();
            return true;
        };

        Window(Context ctx) {
            super(ctx);
            setWillNotDraw(false);
            density = ctx.getResources().getDisplayMetrics().density;
        }

        @Override
        protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            getViewTreeObserver().addOnPreDrawListener(moved);
        }

        @Override
        protected void onDetachedFromWindow() {
            getViewTreeObserver().removeOnPreDrawListener(moved);
            super.onDetachedFromWindow();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            Bitmap pic = Backdrop.sharp();
            getLocationOnScreen(drawnAt);
            if (pic == null) {
                canvas.drawColor(0xFF2B3342);
                return;
            }
            DisplayMetrics m = getResources().getDisplayMetrics();
            // Every window shows the same piece of the picture, the middle of the screen, wherever it is: the
            // choices side by side then differ only in what is drawn over it.
            float sx = (m.widthPixels - getWidth()) / 2f - drawnAt[0];
            float sy = m.heightPixels * 0.45f - getHeight() / 2f - drawnAt[1];
            shifted(sx, sy);
            Backdrop.place(matrix, pic, m.widthPixels, m.heightPixels, drawnAt[0] + sx, drawnAt[1] + sy);
            canvas.drawBitmap(pic, matrix, picture);
        }

        /** Where the picture is taken from, relative to where this window is (px). */
        void shifted(float x, float y) {
        }
    }

    /** A glass chip with the time on it, as the status pill carries it, in one material and edge. */
    static final class GlassChoice extends Window {
        private final LiquidGlass glass;

        GlassChoice(Context ctx, boolean liquid, String material, String edge) {
            super(ctx);
            TextView chip = new TextView(ctx);
            chip.setText(new SimpleDateFormat("HH:mm", Locale.ROOT).format(new Date()));
            chip.setTextColor(0xFFFFFFFF);
            chip.setTextSize(16);
            chip.setGravity(Gravity.CENTER);
            chip.setIncludeFontPadding(false);
            if (UiFont.active(ctx)) chip.setTypeface(UiFont.get(ctx, R.string.font_medium));
            else chip.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            chip.setShadowLayer(3 * density, 0, density * 0.5f, 0x40000000);
            LayoutParams lp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT);
            lp.setMargins(Math.round(16 * density), Math.round(21 * density),
                    Math.round(16 * density), Math.round(21 * density));
            addView(chip, lp);
            if (liquid) {
                glass = LiquidGlass.install(chip, LiquidGlass.CAPSULE, true, true).overWallpaperOnly();
                glass.preview(material, edge);
            } else {
                glass = null;
                GradientDrawable plain = new GradientDrawable();
                plain.setCornerRadius(100 * density);
                plain.setColor("solid".equals(material) ? 0xFF1C1C1F : 0x8C1C1C1F);
                chip.setBackground(plain);
            }
        }

        void style(String material, String edge) {
            if (glass != null) glass.preview(material, edge);
        }

        @Override
        void shifted(float x, float y) {
            if (glass != null) glass.shift(x, y);
        }
    }

    /**
     * Three tiles and a focus moving between them, drawn the way Home's focus style draws it: "glass" a glass
     * highlight that slides under a tile grown a tenth, "tvos" a sprung rise with a lit rim while the others dim,
     * "lift" a larger rise with a sweep of light and a brief tilt. Still (the middle tile focused) until played.
     */
    static final class MotionChoice extends Window {
        private static final int[][] COLORS = {{0xFFFF9147, 0xFFEE5A14}, {0xFF31C9BA, 0xFF0E8A86}, {0xFF5592FF, 0xFF2152D2}};
        private static final int[] PATH = {1, 2, 1, 0};
        private static final float STEP = 1.35f, MOVE = 0.38f;

        private final String style;
        private final Paint tile = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint mark = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint sweep = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF r = new RectF();
        private final Camera camera = new Camera();
        private final Matrix tilt = new Matrix();
        private final Matrix sweepAt = new Matrix();
        private final LinearGradient[] fills = new LinearGradient[3];
        private LinearGradient light;
        private float tileW, tileH, gap, x0;
        private boolean playing;
        private long start;

        MotionChoice(Context ctx, String style) {
            super(ctx);
            this.style = style;
            mark.setColor(0xE6FFFFFF);
            stroke.setStyle(Paint.Style.STROKE);
            stroke.setColor(0xFFFFFFFF);
            fill.setColor(0x33FFFFFF);
        }

        /** Runs the loop while the comparison has focus; still otherwise. */
        void play(boolean on) {
            if (on == playing) return;
            playing = on;
            start = SystemClock.uptimeMillis();
            invalidate();
        }

        @Override
        protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            super.onSizeChanged(w, h, oldw, oldh);
            tileW = w * 0.245f;
            tileH = tileW * 0.6f;
            gap = w * 0.07f;
            x0 = (w - 3 * tileW - 2 * gap) / 2f;
            for (int i = 0; i < 3; i++) {
                fills[i] = new LinearGradient(-tileW / 2, -tileH / 2, tileW / 2, tileH / 2,
                        COLORS[i][0], COLORS[i][1], Shader.TileMode.CLAMP);
            }
            light = new LinearGradient(0, 0, tileW * 0.5f, 0, new int[]{0x00FFFFFF, 0x8CFFFFFF, 0x00FFFFFF},
                    null, Shader.TileMode.CLAMP);
            sweep.setShader(light);
        }

        private float centre(int i) {
            return x0 + tileW / 2 + i * (tileW + gap);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            canvas.drawColor(0x59000000);
            if (tileW <= 0) return;
            float t = playing ? (SystemClock.uptimeMillis() - start) / 1000f : -1f;
            int from = 1, to = 1;
            float p = 1f, since = 10f;
            if (t >= 0f) {
                int step = (int) (t / STEP);
                since = t - step * STEP;
                to = PATH[step % PATH.length];
                from = PATH[(step + PATH.length - 1) % PATH.length];
                p = Math.min(1f, since / MOVE);
            }
            float ease = 1f - (1f - p) * (1f - p) * (1f - p);
            float cy = getHeight() / 2f;
            float radius = 7 * density;

            if ("glass".equals(style)) {   // the highlight slides under the tiles
                float x = centre(from) + (centre(to) - centre(from)) * ease;
                float hw = tileW * 1.32f / 2f, hh = tileH * 1.42f / 2f;
                r.set(x - hw, cy - hh, x + hw, cy + hh);
                canvas.drawRoundRect(r, radius * 1.5f, radius * 1.5f, fill);
                stroke.setStrokeWidth(1.2f * density);
                stroke.setAlpha(150);
                canvas.drawRoundRect(r, radius * 1.5f, radius * 1.5f, stroke);
            }
            for (int pass = 0; pass < 2; pass++) {   // the focused tile last, over its neighbours
                for (int i = 0; i < 3; i++) {
                    float f = (i == to ? ease : 0f) + (i == from && from != to ? 1f - ease : 0f);
                    if (from == to && i == to) f = 1f;
                    if ((pass == 1) != (i == to)) continue;
                    drawTile(canvas, i, f, i == to ? since : 10f, centre(i), cy, radius, p);
                }
            }
            if (playing && isShown()) postInvalidateOnAnimation();
        }

        private void drawTile(Canvas canvas, int i, float f, float since, float cx, float cy, float radius, float p) {
            float scale;
            int alpha = 255;
            float angle = 0f;
            switch (style) {
                case "tvos": {
                    // sprung: a little past and back, as Home's springLift settles
                    float q = since < 10f ? Math.min(1f, since / 0.5f) : 1f;
                    float spring = since < 10f ? 1f - (float) (Math.cos(q * 7.5) * Math.exp(-q * 6.0)) : 1f;
                    scale = 1f + 0.12f * f * (since < 10f && f > 0.5f ? spring : 1f);
                    alpha = Math.round(255 * (1f - 0.38f * (1f - f)));
                    break;
                }
                case "lift":
                    scale = 1f + 0.19f * f;
                    if (since < 10f && f > 0.5f) {
                        angle = (float) (11.0 * Math.sin(since * 10.0) * Math.exp(-since * 3.4));
                    }
                    break;
                default:
                    scale = 1f + 0.10f * f;
                    break;
            }
            canvas.save();
            canvas.translate(cx, cy);
            if (angle != 0f) {
                camera.save();
                camera.rotateY(angle);
                camera.getMatrix(tilt);
                camera.restore();
                canvas.concat(tilt);
            }
            canvas.scale(scale, scale);
            r.set(-tileW / 2, -tileH / 2, tileW / 2, tileH / 2);
            boolean raised = !"glass".equals(style) && f > 0.02f;
            if (raised) tile.setShadowLayer(9 * density * f, 0, 4 * density * f, 0x99000000);
            else tile.clearShadowLayer();
            tile.setShader(fills[i]);
            tile.setAlpha(alpha);
            canvas.drawRoundRect(r, radius, radius, tile);
            mark.setAlpha(Math.round(230 * alpha / 255f));
            canvas.drawCircle(0, 0, tileH * 0.17f, mark);
            if ("tvos".equals(style) && f > 0.02f) {   // the lit rim
                stroke.setStrokeWidth(1.1f * density);
                stroke.setAlpha(Math.round(215 * f));
                canvas.drawRoundRect(r, radius, radius, stroke);
            }
            if ("lift".equals(style) && since < 0.9f && f > 0.5f) {   // the sweep of light across it
                float u = Math.max(0f, Math.min(1f, (since - 0.08f) / 0.62f));
                sweepAt.setTranslate(-tileW * 0.75f + u * tileW * 1.5f - tileW * 0.25f, 0);
                sweepAt.preSkew(-0.5f, 0);
                light.setLocalMatrix(sweepAt);
                canvas.save();
                canvas.clipRect(r);
                canvas.drawRoundRect(r, radius, radius, sweep);
                canvas.restore();
            }
            canvas.restore();
        }
    }
}

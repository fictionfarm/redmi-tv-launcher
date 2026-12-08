package com.gathin.tvhome;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.Shader;
import android.graphics.SweepGradient;
import android.graphics.drawable.Drawable;

/**
 * The light on a lifted tile (focus_style lift), drawn as the card's foreground and clipped by its rounded outline:
 * a soft light from the top edge while the tile is focused, and a band of light that crosses it once when focus
 * arrives, in the direction focus moved. Two gradients, built once per tile size and moved with a matrix, so a
 * frame of the sweep costs two rectangle fills on one small tile.
 */
final class FocusSheen extends Drawable {
    /** focus_style tvos: how dark an unfocused tile is shaded, as alpha out of 255 (about 9%). */
    static final int DIM_ALPHA = 23;
    private final Paint top = new Paint();
    private final Paint band = new Paint();
    /**
     * focus_style tvos: no sweep. A fine rim of light round the focused tile, as on the glass (LiquidGlass): along all
     * four sides, faded out over the top right and bottom left corners; a quieter top light; and a shade over the tile
     * while unfocused.
     */
    private final boolean rim;
    private final float density;
    private final Paint rimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint shade = new Paint();
    /** 0 to 1: how much of the unfocused shade shows (rim mode). */
    private float dim;
    private final Matrix matrix = new Matrix();
    private LinearGradient bandShader;
    private int builtW, builtH;
    /** 0 to 1: how much of the top light shows (it fades with the lift). */
    private float amount;
    /** 0 to 1 across the tile while the band sweeps, or -1 when there is none. */
    private float sweep = -1f;
    /** The band travels this way: +1 left to right, -1 right to left. */
    private int direction = 1;

    FocusSheen() {
        this(false, 1f);
    }

    FocusSheen(boolean rim, float density) {
        this.rim = rim;
        this.density = density;
        rimPaint.setStyle(Paint.Style.STROKE);
        shade.setColor(0xFF000000);
    }

    float amount() {
        return amount;
    }

    float dim() {
        return dim;
    }

    void setDim(float dim) {
        if (dim == this.dim) return;
        this.dim = dim;
        invalidateSelf();
    }

    void setAmount(float amount) {
        if (amount == this.amount) return;
        this.amount = amount;
        invalidateSelf();
    }

    void setSweep(float sweep, int direction) {
        this.sweep = sweep;
        this.direction = direction < 0 ? -1 : 1;
        invalidateSelf();
    }

    private void build(int w, int h) {
        builtW = w;
        builtH = h;
        top.setShader(new LinearGradient(0, 0, 0, h * 0.62f,
                new int[]{0x33FFFFFF, 0x12FFFFFF, 0x00FFFFFF}, new float[]{0f, 0.4f, 1f}, Shader.TileMode.CLAMP));
        // A diagonal band about 40% of the tile wide, clear on both sides; CLAMP keeps everything outside it clear.
        if (rim) rimPaint.setShader(rimLight(w, h, AppAdapter.cornerRadius(w, density)));
        float gw = w * 0.42f, gh = h * 0.42f;
        bandShader = new LinearGradient(0, 0, gw, gh,
                new int[]{0x00FFFFFF, 0x00FFFFFF, 0x3DFFFFFF, 0x00FFFFFF, 0x00FFFFFF},
                new float[]{0f, 0.3f, 0.5f, 0.7f, 1f}, Shader.TileMode.CLAMP);
        band.setShader(bandShader);
    }

    @Override
    public void draw(Canvas canvas) {
        Rect b = getBounds();
        int w = b.width(), h = b.height();
        if (rim) {
            drawRim(canvas, b, w, h);
            return;
        }
        if (w <= 0 || h <= 0 || amount <= 0f) return;
        if (w != builtW || h != builtH) build(w, h);
        canvas.save();
        canvas.translate(b.left, b.top);
        top.setAlpha(Math.round(255 * amount));
        canvas.drawRect(0, 0, w, h, top);
        if (sweep >= 0f && sweep <= 1f) {
            // From just off one side to just off the other, fading in and out at the ends.
            float travel = w * 1.5f;
            float x = direction > 0 ? -w * 0.6f + sweep * travel : w * 0.9f - sweep * travel;
            matrix.setTranslate(x, 0);
            bandShader.setLocalMatrix(matrix);
            float edge = Math.min(1f, Math.min(sweep, 1f - sweep) * 5f);
            band.setAlpha(Math.round(255 * amount * edge));
            canvas.drawRect(0, 0, w, h, band);
        }
        canvas.restore();
    }

    /** The rim's white where it is lit: Glisse's rim on a light page, 0.3 at the edge, spread over a 1.2 dp stroke. */
    private static final int RIM_ALPHA = 0x3D;

    /**
     * The light round a {@code w} by {@code h} tile with corners {@code r} across: {@link #RIM_ALPHA} along the sides,
     * none in the middle of the top right and bottom left corners' arcs, as Glisse's rim (|nx + ny|^1.5) has it.
     */
    private static Shader rimLight(int w, int h, float r) {
        float cx = w / 2f, cy = h / 2f, k = r * (1f - 0.70710677f);
        // Where the bottom left arc leaves the bottom side, its middle, and where it meets the left side, as turns
        // clockwise from the right; the top right arc is half a turn on.
        float from = turn(-(cx - r), cy), mid = turn(-(cx - k), cy - k), to = turn(-cx, cy - r);
        int lit = RIM_ALPHA << 24 | 0xFFFFFF, half = Math.round(RIM_ALPHA * 0.4f) << 24 | 0xFFFFFF, dark = 0x00FFFFFF;
        return new SweepGradient(cx, cy,
                new int[]{lit, lit, half, dark, half, lit, lit, half, dark, half, lit, lit},
                new float[]{0f, from, (from + mid) / 2f, mid, (mid + to) / 2f, to,
                        from + 0.5f, (from + mid) / 2f + 0.5f, mid + 0.5f, (mid + to) / 2f + 0.5f, to + 0.5f, 1f});
    }

    /** The direction of (x, y) from the centre, y down, as a share of a turn clockwise from the right, 0 to 1. */
    private static float turn(float x, float y) {
        double a = Math.atan2(y, x) / (2 * Math.PI);
        return (float) (a < 0 ? a + 1 : a);
    }

    private void drawRim(Canvas canvas, Rect b, int w, int h) {
        if (w <= 0 || h <= 0 || (amount <= 0f && dim <= 0f)) return;
        if (w != builtW || h != builtH) build(w, h);
        canvas.save();
        canvas.translate(b.left, b.top);
        if (dim > 0f) {
            shade.setAlpha(Math.round(DIM_ALPHA * dim));
            canvas.drawRect(0, 0, w, h, shade);
        }
        if (amount > 0f) {
            top.setAlpha(Math.round(110 * amount));
            canvas.drawRect(0, 0, w, h, top);
            // The card's outline clips its foreground, so this follows the rounded corners at the tile's own radius.
            float stroke = 1.22f * density;
            float r = AppAdapter.cornerRadius(w, density) - stroke / 2f;
            rimPaint.setStrokeWidth(stroke);
            rimPaint.setAlpha(Math.round(255 * amount));
            canvas.drawRoundRect(stroke / 2f, stroke / 2f, w - stroke / 2f, h - stroke / 2f, r, r, rimPaint);
        }
        canvas.restore();
    }

    @Override public void setAlpha(int alpha) { }
    @Override public void setColorFilter(ColorFilter colorFilter) { }
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}

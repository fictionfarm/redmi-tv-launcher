package com.gathin.tvhome;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;

/**
 * The light on a lifted tile (focus_style lift), drawn as the card's foreground and clipped by its rounded outline:
 * a soft light from the top edge while the tile is focused, and a band of light that crosses it once when focus
 * arrives, in the direction focus moved. Two gradients, built once per tile size and moved with a matrix, so a
 * frame of the sweep costs two rectangle fills on one small tile.
 */
final class FocusSheen extends Drawable {
    private final Paint top = new Paint();
    private final Paint band = new Paint();
    private final Matrix matrix = new Matrix();
    private LinearGradient bandShader;
    private int builtW, builtH;
    /** 0 to 1: how much of the top light shows (it fades with the lift). */
    private float amount;
    /** 0 to 1 across the tile while the band sweeps, or -1 when there is none. */
    private float sweep = -1f;
    /** The band travels this way: +1 left to right, -1 right to left. */
    private int direction = 1;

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

    @Override public void setAlpha(int alpha) { }
    @Override public void setColorFilter(ColorFilter colorFilter) { }
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}

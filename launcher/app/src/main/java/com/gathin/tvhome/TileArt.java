package com.gathin.tvhome;

import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.ImageDecoder;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.os.Build;

import java.io.IOException;

/**
 * Tile banners as sharp as a 1080p tile can show them on a 4K panel.
 *
 * <p>Android decodes a bitmap resource scaled from its density bucket to the screen's: Mango TV's 288 px mdpi banner
 * came out 576 px wide and CIBN's 320 px hdpi one 427, and the GPU then drew that into a tile about 230 px wide with
 * its plain filter, which below half size skips source pixels and frays thin letters. {@link #decode} takes a banner at
 * its own pixels (ImageDecoder only ever scales down, for apps targeting Android 9 and later). {@link #sized} makes the
 * tile's copy at the size the focused tile shows it: the part the tile's centre crop shows, resampled with a cubic
 * (Catmull-Rom) widened by the reduction so every source pixel counts, then a light unsharp mask, as the TV scales the
 * whole 1080p screen up to its panel and that softens every edge. An unfocused tile draws the same copy a little
 * smaller, which the GPU's filter does cleanly. In software, once per tile size, off the main thread (AppAdapter).
 */
final class TileArt {
    /** How much of what the mask's blur takes away is added back: firmer edges without a halo you can see. */
    private static final float SHARPEN = 0.5f;

    private TileArt() {
    }

    /** The bitmap resource at its own pixels, in software (the tile's colour is sampled from it); null where it is
     *  not a bitmap (a vector, a shape) or before Android 9. */
    static Drawable decode(Resources res, int id) {
        if (Build.VERSION.SDK_INT < 28) return null;
        try {
            return ImageDecoder.decodeDrawable(ImageDecoder.createSource(res, id),
                    (decoder, info, source) -> decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE));
        } catch (IOException | RuntimeException notABitmap) {
            return null;
        }
    }

    /**
     * {@code banner} made for a tile shown {@code w} by {@code h} px. The banner itself where it is not a software
     * bitmap, where it is no larger than the tile (the GPU enlarges as well as anything here would), or on failure.
     */
    static Drawable sized(Resources res, Drawable banner, int w, int h) {
        if (!(banner instanceof BitmapDrawable) || w <= 0 || h <= 0) return banner;
        Bitmap src = ((BitmapDrawable) banner).getBitmap();
        if (src == null || src.isRecycled() || src.getConfig() == Bitmap.Config.HARDWARE) return banner;
        int sw = src.getWidth(), sh = src.getHeight();
        float scale = Math.max(w / (float) sw, h / (float) sh);
        if (scale >= 1f) return banner;
        try {
            // The middle of the banner that a centre crop into w by h shows.
            int cw = Math.max(1, Math.min(sw, Math.round(w / scale))), ch = Math.max(1, Math.min(sh, Math.round(h / scale)));
            int[] px = new int[cw * ch];
            src.getPixels(px, 0, cw, (sw - cw) / 2, (sh - ch) / 2, cw, ch);
            float[] across = pass(premultiplied(px), cw, ch, w, true);
            float[] out = pass(across, w, ch, h, false);
            sharpen(out, w, h);
            Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            bmp.setPixels(colors(out), 0, w, 0, 0, w, h);
            bmp.setHasAlpha(src.hasAlpha());
            return new BitmapDrawable(res, bmp);
        } catch (RuntimeException | OutOfMemoryError failure) {
            return banner;
        }
    }

    /** Catmull-Rom: sharp for a cubic, and exact on the samples themselves. */
    private static float cubic(float x) {
        x = Math.abs(x);
        if (x < 1f) return (1.5f * x - 2.5f) * x * x + 1f;
        if (x < 2f) return ((-0.5f * x + 2.5f) * x - 4f) * x + 2f;
        return 0f;
    }

    /**
     * One direction of the resize: {@code in} is {@code w} by {@code h} pixels of four floats (premultiplied a, r, g,
     * b); along x ({@code alongX}) or y its {@code w} or {@code h} samples become {@code to}, the other side stays.
     */
    private static float[] pass(float[] in, int w, int h, int to, boolean alongX) {
        int from = alongX ? w : h, lines = alongX ? h : w;
        int ow = alongX ? to : w, oh = alongX ? h : to;
        float[] out = new float[ow * oh * 4];
        float ratio = from / (float) to;
        float widen = Math.max(1f, ratio);   // a reduction widens the filter, so no source pixel is skipped
        float support = 2f * widen;
        for (int o = 0; o < to; o++) {
            float centre = (o + 0.5f) * ratio - 0.5f;
            int first = (int) Math.floor(centre - support) + 1;
            int count = (int) Math.floor(centre + support) - first + 1;
            float[] weight = new float[count];
            float total = 0f;
            for (int i = 0; i < count; i++) {
                weight[i] = cubic((first + i - centre) / widen);
                total += weight[i];
            }
            if (total == 0f) total = 1f;
            for (int line = 0; line < lines; line++) {
                float a = 0f, r = 0f, g = 0f, b = 0f;
                for (int i = 0; i < count; i++) {
                    int s = Math.max(0, Math.min(from - 1, first + i));
                    int at = 4 * (alongX ? line * w + s : s * w + line);
                    float k = weight[i];
                    a += in[at] * k;
                    r += in[at + 1] * k;
                    g += in[at + 2] * k;
                    b += in[at + 3] * k;
                }
                int put = 4 * (alongX ? line * ow + o : o * ow + line);
                out[put] = a / total;
                out[put + 1] = r / total;
                out[put + 2] = g / total;
                out[put + 3] = b / total;
            }
        }
        return out;
    }

    /** Unsharp mask on the colour (not the alpha): each value plus SHARPEN times its difference from a 3x3 blur. */
    private static void sharpen(float[] p, int w, int h) {
        float[] row = new float[p.length];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int at = 4 * (y * w + x), left = 4 * (y * w + Math.max(0, x - 1)), right = 4 * (y * w + Math.min(w - 1, x + 1));
                for (int c = 1; c < 4; c++) row[at + c] = (p[left + c] + 2f * p[at + c] + p[right + c]) * 0.25f;
            }
        }
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int at = 4 * (y * w + x), up = 4 * (Math.max(0, y - 1) * w + x), down = 4 * (Math.min(h - 1, y + 1) * w + x);
                for (int c = 1; c < 4; c++) {
                    float blur = (row[up + c] + 2f * row[at + c] + row[down + c]) * 0.25f;
                    p[at + c] += SHARPEN * (p[at + c] - blur);
                }
            }
        }
    }

    private static float[] premultiplied(int[] px) {
        float[] p = new float[px.length * 4];
        for (int i = 0; i < px.length; i++) {
            int c = px[i];
            int alpha = c >>> 24;
            float k = alpha / 255f;
            p[4 * i] = alpha;
            p[4 * i + 1] = ((c >> 16) & 0xFF) * k;
            p[4 * i + 2] = ((c >> 8) & 0xFF) * k;
            p[4 * i + 3] = (c & 0xFF) * k;
        }
        return p;
    }

    /** Back to ARGB colours, each channel kept between none and its alpha (the cubic and the mask overshoot). */
    private static int[] colors(float[] p) {
        int[] px = new int[p.length / 4];
        for (int i = 0; i < px.length; i++) {
            float a = Math.max(0f, Math.min(255f, p[4 * i]));
            if (a < 0.5f) continue;
            float k = 255f / a;
            int r = Math.round(Math.max(0f, Math.min(a, p[4 * i + 1])) * k);
            int g = Math.round(Math.max(0f, Math.min(a, p[4 * i + 2])) * k);
            int b = Math.round(Math.max(0f, Math.min(a, p[4 * i + 3])) * k);
            px[i] = Math.round(a) << 24 | Math.min(255, r) << 16 | Math.min(255, g) << 8 | Math.min(255, b);
        }
        return px;
    }
}

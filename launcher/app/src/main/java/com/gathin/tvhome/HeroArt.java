package com.gathin.tvhome;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;

/**
 * The cinematic shelf's backdrop: an app's artwork reduced to 48×27 pixels, saturated and smoothed,
 * then stretched over the screen by its ImageView. Bilinear filtering of an image that small is a
 * blur that costs one tiny texture; a real blur would mean RenderScript or a shader pass per frame,
 * which a 1 GB TV cannot spare.
 */
final class HeroArt {
    static final int W = 48, H = 27;
    private static final float SATURATION = 1.7f;

    private HeroArt() {
    }

    /** The softened artwork, about 5 KB; null when there is nothing to draw. */
    static Bitmap from(Drawable live) {
        if (live == null) return null;
        // Draw a private copy: changing the bounds of the drawable a tile shows would blank the tile.
        Drawable d = live.getConstantState() != null ? live.getConstantState().newDrawable().mutate() : live;
        Rect saved = new Rect(d.getBounds());
        Bitmap big = Bitmap.createBitmap(W * 4, H * 4, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(big);
        c.drawColor(Color.BLACK);
        d.setBounds(0, 0, big.getWidth(), big.getHeight());
        d.draw(c);
        d.setBounds(saved);
        // Halve twice: each filtered halving averages 2×2 pixels, where one 4× step would skip most of them.
        Bitmap half = Bitmap.createScaledBitmap(big, W * 2, H * 2, true);
        big.recycle();
        Bitmap small = Bitmap.createScaledBitmap(half, W, H, true);
        half.recycle();

        int[] px = new int[W * H];
        small.getPixels(px, 0, W, 0, 0, W, H);
        saturate(px);
        // Three box passes approximate a gaussian, so the stretched image shows no seams between pixels.
        for (int pass = 0; pass < 3; pass++) {
            px = boxBlur(px, W, H, 2, true);
            px = boxBlur(px, W, H, 2, false);
        }
        Bitmap out = small.isMutable() ? small : small.copy(Bitmap.Config.ARGB_8888, true);
        if (out != small) small.recycle();
        out.setPixels(px, 0, W, 0, 0, W, H);
        return out;
    }

    /**
     * Darkens the artwork into a backdrop for the lifted (tvOS) shelf, reduced first to its colours (colourField):
     * brightness goes into a low band, so a
     * white or bright banner never floods the screen, and the near-grey parts take the app's accent hue, so a logo
     * on white gives a dark wash in the logo's colour instead of grey. Changes art in place and returns it.
     */
    static Bitmap deepen(Bitmap art, int accent) {
        if (art == null || !art.isMutable()) return art;
        int w = art.getWidth(), h = art.getHeight();
        int[] px = new int[w * h];
        art.getPixels(px, 0, w, 0, 0, w, h);
        colourField(px, w, h);
        float[] a = new float[3], hsv = new float[3];
        Color.colorToHSV(accent, a);
        for (int i = 0; i < px.length; i++) {
            Color.colorToHSV(px[i], hsv);
            float grey = Math.max(0f, Math.min(1f, (0.35f - hsv[1]) / 0.35f));
            if (grey > 0f && a[1] >= 0.2f) {
                hsv[0] = a[0];
                hsv[1] = hsv[1] + (a[1] * 0.8f - hsv[1]) * grey;
            }
            // A little less colour all round, so a vivid banner (a green, an orange) sits with the others.
            hsv[1] *= 0.85f;
            // Lower rows a little darker still, towards the dock.
            float row = (i / w) / (float) (h - 1);
            hsv[2] = (0.10f + hsv[2] * 0.36f) * (1f - 0.25f * row);
            px[i] = Color.HSVToColor(hsv);
        }
        art.setPixels(px, 0, w, 0, 0, w, h);
        return art;
    }

    /**
     * Keeps the artwork's colours and drops its shapes: the average colour of each of 3×2 cells, blended smoothly
     * between the cells' centres. A banner's logo otherwise survives the blur as a soft blob behind the shelf's name.
     */
    private static void colourField(int[] px, int w, int h) {
        final int cols = 3, rows = 2;
        float[] r = new float[cols * rows], g = new float[cols * rows], b = new float[cols * rows];
        int[] n = new int[cols * rows];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int c = (y * rows / h) * cols + x * cols / w;
                int p = px[y * w + x];
                r[c] += (p >> 16) & 0xFF;
                g[c] += (p >> 8) & 0xFF;
                b[c] += p & 0xFF;
                n[c]++;
            }
        }
        for (int c = 0; c < n.length; c++) {
            if (n[c] == 0) continue;
            r[c] /= n[c];
            g[c] /= n[c];
            b[c] /= n[c];
        }
        for (int y = 0; y < h; y++) {
            float fy = clamp((y + 0.5f) * rows / h - 0.5f, 0f, rows - 1);
            int y0 = (int) fy, y1 = Math.min(y0 + 1, rows - 1);
            float ty = smooth(fy - y0);
            for (int x = 0; x < w; x++) {
                float fx = clamp((x + 0.5f) * cols / w - 0.5f, 0f, cols - 1);
                int x0 = (int) fx, x1 = Math.min(x0 + 1, cols - 1);
                float tx = smooth(fx - x0);
                int c00 = y0 * cols + x0, c01 = y0 * cols + x1, c10 = y1 * cols + x0, c11 = y1 * cols + x1;
                px[y * w + x] = 0xFF000000
                        | Math.round(mix(r, c00, c01, c10, c11, tx, ty)) << 16
                        | Math.round(mix(g, c00, c01, c10, c11, tx, ty)) << 8
                        | Math.round(mix(b, c00, c01, c10, c11, tx, ty));
            }
        }
    }

    private static float mix(float[] v, int c00, int c01, int c10, int c11, float tx, float ty) {
        float top = v[c00] + (v[c01] - v[c00]) * tx;
        float bottom = v[c10] + (v[c11] - v[c10]) * tx;
        return Math.max(0f, Math.min(255f, top + (bottom - top) * ty));
    }

    private static float smooth(float t) {
        return t * t * (3f - 2f * t);
    }

    private static float clamp(float v, float lo, float hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    private static void saturate(int[] px) {
        for (int i = 0; i < px.length; i++) {
            int p = px[i];
            int r = Color.red(p), g = Color.green(p), b = Color.blue(p);
            float lum = 0.2126f * r + 0.7152f * g + 0.0722f * b;
            px[i] = Color.rgb(clamp(lum + (r - lum) * SATURATION), clamp(lum + (g - lum) * SATURATION),
                    clamp(lum + (b - lum) * SATURATION));
        }
    }

    private static int clamp(float v) {
        return v < 0 ? 0 : v > 255 ? 255 : Math.round(v);
    }

    /** One box blur pass along rows (horizontal) or columns, edges clamped. */
    private static int[] boxBlur(int[] src, int w, int h, int radius, boolean horizontal) {
        int[] dst = new int[src.length];
        int lines = horizontal ? h : w, length = horizontal ? w : h, span = 2 * radius + 1;
        for (int line = 0; line < lines; line++) {
            for (int i = 0; i < length; i++) {
                int r = 0, g = 0, b = 0;
                for (int k = -radius; k <= radius; k++) {
                    int j = Math.max(0, Math.min(length - 1, i + k));
                    int p = horizontal ? src[line * w + j] : src[j * w + line];
                    r += Color.red(p);
                    g += Color.green(p);
                    b += Color.blue(p);
                }
                dst[horizontal ? line * w + i : i * w + line] = Color.rgb(r / span, g / span, b / span);
            }
        }
        return dst;
    }
}

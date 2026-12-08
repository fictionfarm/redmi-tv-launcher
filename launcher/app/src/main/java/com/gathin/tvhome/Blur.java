package com.gathin.tvhome;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;

/**
 * A real blur for small bitmaps (photo_home): three box passes, close to a Gaussian, on a copy a quarter or an eighth
 * of the screen across. The GPU's filtering stretches it back over the screen without the blocks a 48-pixel copy shows.
 */
final class Blur {
    private Blur() {
    }

    /** Box-blurs an ARGB_8888 bitmap in place, {@code passes} times with this radius in pixels. */
    static void box(Bitmap bmp, int radius, int passes) {
        if (radius < 1 || passes < 1) return;
        int w = bmp.getWidth(), h = bmp.getHeight();
        int[] px = new int[w * h];
        int[] tmp = new int[w * h];
        bmp.getPixels(px, 0, w, 0, 0, w, h);
        for (int i = 0; i < passes; i++) {
            pass(px, tmp, w, h, radius);   // rows of px into tmp, turned on its side
            pass(tmp, px, h, w, radius);   // and back: tmp's rows are px's columns
        }
        bmp.setPixels(px, 0, w, 0, 0, w, h);
    }

    /** Blurs each row of src (w by h) and writes it as a column of dst (h by w). */
    private static void pass(int[] src, int[] dst, int w, int h, int r) {
        int div = 2 * r + 1, half = div / 2;
        for (int y = 0; y < h; y++) {
            int row = y * w;
            int sa = 0, sr = 0, sg = 0, sb = 0;
            for (int i = -r; i <= r; i++) {
                int c = src[row + Math.max(0, Math.min(w - 1, i))];
                sa += c >>> 24;
                sr += (c >> 16) & 255;
                sg += (c >> 8) & 255;
                sb += c & 255;
            }
            for (int x = 0; x < w; x++) {
                dst[x * h + y] = ((sa + half) / div) << 24 | ((sr + half) / div) << 16
                        | ((sg + half) / div) << 8 | (sb + half) / div;
                int out = src[row + Math.max(0, x - r)];
                int in = src[row + Math.min(w - 1, x + r + 1)];
                sa += (in >>> 24) - (out >>> 24);
                sr += ((in >> 16) & 255) - ((out >> 16) & 255);
                sg += ((in >> 8) & 255) - ((out >> 8) & 255);
                sb += (in & 255) - (out & 255);
            }
        }
    }

    /**
     * The part of {@code picture} a centre-cropped full-screen view shows, at {@code w} by {@code h} (the screen's
     * shape), mutable ARGB_8888. Halved in filtered steps, so each small pixel averages its patch of the picture.
     */
    static Bitmap screenCopy(Bitmap picture, int screenW, int screenH, int w, int h) {
        int pw = picture.getWidth(), ph = picture.getHeight();
        float cover = Math.max(screenW / (float) pw, screenH / (float) ph);
        int cw = Math.min(pw, Math.round(screenW / cover)), ch = Math.min(ph, Math.round(screenH / cover));
        Bitmap step = Bitmap.createBitmap(picture, (pw - cw) / 2, (ph - ch) / 2, cw, ch);
        while (step.getWidth() >= 2 * w * 2 && step.getHeight() >= 2 * h * 2) {
            Bitmap next = Bitmap.createScaledBitmap(step, step.getWidth() / 2, step.getHeight() / 2, true);
            if (step != picture && step != next) step.recycle();
            step = next;
        }
        Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Matrix m = new Matrix();
        m.setScale(w / (float) step.getWidth(), h / (float) step.getHeight());
        new Canvas(out).drawBitmap(step, m, new Paint(Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG));
        if (step != picture) step.recycle();
        return out;
    }
}

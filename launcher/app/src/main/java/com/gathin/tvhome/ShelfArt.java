package com.gathin.tvhome;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;

import java.io.File;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/**
 * A theme's own top shelf pictures: shelf/&lt;package&gt;.jpg (or .png, .webp) under the theme directory, shown
 * behind the dock while that app is focused, in place of the softened artwork HeroArt makes from its banner.
 * The folder is listed once, when Home starts (a theme push restarts it). Pictures are decoded off the main thread
 * at no more than the screen's width, without alpha, and the last few are kept: a 1080p one is about 4 MB.
 */
final class ShelfArt {
    private static final int CACHE_BYTES = 12 * 1024 * 1024;

    private final Map<String, File> files = new HashMap<>();
    private final int maxWidth;
    private final LruCache<String, Bitmap> cache = new LruCache<String, Bitmap>(CACHE_BYTES) {
        @Override protected int sizeOf(String key, Bitmap value) { return value.getByteCount(); }
    };
    private final Handler main = new Handler(Looper.getMainLooper());
    private ExecutorService worker;

    ShelfArt(File themeDir, int screenWidth) {
        maxWidth = Math.max(640, screenWidth);
        File[] list = themeDir == null ? null : new File(themeDir, ThemeFiles.SHELF)
                .listFiles((d, name) -> ThemeFiles.collectionImage(name));
        if (list == null) return;
        for (File f : list) {
            String name = f.getName();
            files.put(name.substring(0, name.lastIndexOf('.')), f);
        }
    }

    /** True when the theme has a picture for this package. */
    boolean has(String pkg) {
        return pkg != null && files.containsKey(pkg);
    }

    /** The decoded picture if it is still kept, else null. */
    Bitmap cached(String pkg) {
        return pkg == null ? null : cache.get(pkg);
    }

    /** Decodes the picture on a worker thread and hands it over on the main thread (nothing when it cannot be read). */
    void load(String pkg, Consumer<Bitmap> done) {
        File f = pkg == null ? null : files.get(pkg);
        if (f == null) return;
        if (worker == null) worker = Executors.newSingleThreadExecutor();
        worker.execute(() -> {
            Bitmap b = decode(f);
            if (b == null) return;
            main.post(() -> {
                cache.put(pkg, b);
                done.accept(b);
            });
        });
    }

    private Bitmap decode(File f) {
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(f.getPath(), o);
            if (o.outWidth <= 0) return null;
            int sample = 1;
            while (o.outWidth / (sample * 2) >= maxWidth) sample *= 2;
            BitmapFactory.Options d = new BitmapFactory.Options();
            d.inSampleSize = sample;
            d.inPreferredConfig = Bitmap.Config.RGB_565;
            return BitmapFactory.decodeFile(f.getPath(), d);
        } catch (RuntimeException | OutOfMemoryError e) {
            return null;
        }
    }

    void clear() {
        cache.evictAll();
    }

    void shutdown() {
        if (worker != null) worker.shutdownNow();
        main.removeCallbacksAndMessages(null);
    }
}

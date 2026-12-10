package com.gathin.tvhome;

import android.Manifest;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.media.ExifInterface;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;
import android.util.Size;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Photos and videos added in Settings from the TV's own storage or a USB drive. A copy goes into the theme folder's
 * {@code wallpapers/} (Home's photos) or {@code aerials/} (the aerial screen saver), beside the theme's own, so Home
 * and the screen saver play it as they play those: they need no storage permission of their own, and a copy stays
 * when the drive is unplugged. The original is only read. A photo larger than the screen needs is stored at the size
 * that still covers 1920 by 1080, turned upright as its EXIF orientation says; a JPEG that is small enough already,
 * and every video, is copied byte for byte.
 *
 * <p>Each copy is remembered with its original (name, size and date), so the list can tick it and OK can take it
 * out again. A file already in the folder under the original's own name and size counts as its copy too: that is how
 * the theme's pictures and videos show as added once the same files are in the TV's storage.
 */
final class MediaImports {
    static final String PREFS = "media_imports";
    /** At most this many of the newest are listed, besides the ones added: a USB drive can hold thousands. */
    static final int LIMIT = 120;
    /** A photo is kept no larger than it takes to cover this: the size Home's UI is drawn at. */
    static final int SCREEN_W = 1920, SCREEN_H = 1080;
    /** A video's frame, for the left card; the grid scales it down. */
    static final int FRAME_W = 960, FRAME_H = 540;
    /** WallpaperRotation leaves out pictures larger than this. */
    private static final long MAX_PHOTO_BYTES = 10L * 1024 * 1024;
    /** Room a copy leaves free on the TV. */
    private static final long SPARE_BYTES = 256L * 1024 * 1024;
    private static final String PHOTO = "i|", VIDEO = "v|";

    static final int OK = 0, FAILED = 1, NO_SPACE = 2;

    /** One photo or video: an original the TV's media index lists, or a copy whose original is no longer there. */
    static final class Item {
        /** The original in the media index; null when it is gone (the drive is out, or the file was deleted). */
        Uri uri;
        String key, name, folder, mime;
        boolean video, removable;
        /** modified: for the order only, newest first. */
        long size, modified, durationMs;
        int width, height;
        /** The copy Home or the screen saver uses, while it is added. */
        File copy;
    }

    /** Told on the main thread how a copy started by {@link #add} goes. */
    interface Listener {
        /** Percent copied, or -1 while a photo is being made. */
        void progress(String key, int percent);

        void done(String key, int result, File copy);
    }

    /** One copy at a time, and on past the page that started it: Back during a long video does not stop it. */
    private static final ExecutorService COPIER = Executors.newSingleThreadExecutor();
    private static final Map<String, Integer> BUSY = new ConcurrentHashMap<>();
    /** The Settings page on screen, if any; a page that opens while a copy runs sees it through this. */
    static volatile Listener listener;

    private MediaImports() { }

    // ---- permission ----

    static String[] permissions() {
        if (Build.VERSION.SDK_INT >= 33) {
            return new String[]{"android.permission.READ_MEDIA_IMAGES", "android.permission.READ_MEDIA_VIDEO"};
        }
        return new String[]{Manifest.permission.READ_EXTERNAL_STORAGE};
    }

    static boolean allowed(Context ctx) {
        for (String p : permissions()) {
            if (ctx.checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) return false;
        }
        return true;
    }

    // ---- listing ----

    static File folder(Context ctx, boolean video) {
        File dir = Config.dir(ctx);
        return dir == null ? null : new File(dir, video ? Aerials.DIR : ThemeFiles.WALLPAPERS);
    }

    /**
     * The photos (or videos) on every storage the TV's media index covers, the internal one and USB drives, newest
     * first: up to {@link #LIMIT}, then any older ones that are added, then the copies whose original is gone. A file
     * the index has not scanned yet (it has no size or date) is read for its size and counts as the newest.
     */
    @SuppressWarnings("deprecation")   // DATA, for Android 9 and earlier only
    static List<Item> list(Context ctx, boolean video) {
        File folder = folder(ctx, video);
        SharedPreferences prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        Map<String, ?> saved = prefs.getAll();
        SharedPreferences.Editor edit = prefs.edit();
        ContentResolver cr = ctx.getContentResolver();
        List<Item> found = new ArrayList<>();
        boolean q = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q;
        Uri base = video ? MediaStore.Video.Media.EXTERNAL_CONTENT_URI : MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
        List<String> columns = new ArrayList<>(Arrays.asList(MediaStore.MediaColumns._ID,
                MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.DATE_MODIFIED,
                MediaStore.MediaColumns.DATE_ADDED, MediaStore.MediaColumns.WIDTH, MediaStore.MediaColumns.HEIGHT,
                MediaStore.MediaColumns.MIME_TYPE));
        if (video) columns.add(MediaStore.Video.VideoColumns.DURATION);
        if (q) {
            columns.add(MediaStore.MediaColumns.VOLUME_NAME);
            columns.add(MediaStore.MediaColumns.RELATIVE_PATH);
        } else {
            columns.add(MediaStore.MediaColumns.DATA);
        }
        String primary = Environment.getExternalStorageDirectory().getPath();
        try (Cursor c = cr.query(base, columns.toArray(new String[0]), null, null, null)) {
            if (c != null) {
                int id = c.getColumnIndexOrThrow(MediaStore.MediaColumns._ID);
                int name = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME);
                int size = c.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE);
                int modified = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_MODIFIED);
                int added = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_ADDED);
                int width = c.getColumnIndexOrThrow(MediaStore.MediaColumns.WIDTH);
                int height = c.getColumnIndexOrThrow(MediaStore.MediaColumns.HEIGHT);
                int mime = c.getColumnIndexOrThrow(MediaStore.MediaColumns.MIME_TYPE);
                int duration = video ? c.getColumnIndexOrThrow(MediaStore.Video.VideoColumns.DURATION) : -1;
                int volume = q ? c.getColumnIndexOrThrow(MediaStore.MediaColumns.VOLUME_NAME) : -1;
                int relative = q ? c.getColumnIndexOrThrow(MediaStore.MediaColumns.RELATIVE_PATH) : -1;
                int data = q ? -1 : c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATA);
                while (c.moveToNext()) {
                    Item it = new Item();
                    it.video = video;
                    it.name = c.getString(name);
                    it.mime = c.getString(mime);
                    it.width = c.getInt(width);
                    it.height = c.getInt(height);
                    if (!wanted(it)) continue;
                    it.uri = ContentUris.withAppendedId(base, c.getLong(id));
                    it.size = c.getLong(size);
                    if (it.size <= 0) it.size = statSize(cr, it.uri);
                    if (it.size <= 0) continue;
                    it.modified = !c.isNull(modified) ? c.getLong(modified)
                            : !c.isNull(added) ? c.getLong(added) : Long.MAX_VALUE;
                    if (video) it.durationMs = c.getLong(duration);
                    if (q) {
                        it.removable = !MediaStore.VOLUME_EXTERNAL_PRIMARY.equals(c.getString(volume));
                        it.folder = trimSlash(c.getString(relative));
                    } else {
                        String path = c.getString(data);
                        it.removable = path != null && !path.startsWith(primary + "/");
                        File parent = path == null ? null : new File(path).getParentFile();
                        it.folder = parent == null ? "" : parent.getName();
                    }
                    it.key = key(video, it.name, it.size);
                    found.add(it);
                }
            }
        } catch (RuntimeException e) {
            // no permission, or the media index is not there: nothing found
        }
        Collections.sort(found, (a, b) -> Long.compare(b.modified, a.modified));
        List<Item> items = new ArrayList<>();
        Set<String> listed = new HashSet<>(), claimed = new HashSet<>();
        for (Item it : found) {
            if (!listed.add(it.key)) continue;   // the same file in two places: once, the newer
            it.copy = copyOf(folder, it, saved.get(it.key), edit);
            if (items.size() >= LIMIT && it.copy == null) continue;
            if (it.copy != null) claimed.add(it.copy.getName());
            items.add(it);
        }
        String prefix = video ? VIDEO : PHOTO;
        for (Map.Entry<String, ?> e : saved.entrySet()) {
            if (!e.getKey().startsWith(prefix) || listed.contains(e.getKey()) || !(e.getValue() instanceof String)) continue;
            String file = (String) e.getValue();
            File copy = folder == null ? null : new File(folder, file);
            Item it = parse(e.getKey());
            if (copy == null || !copy.isFile() || claimed.contains(file) || it == null) {
                edit.remove(e.getKey());   // gone, or another original's copy now
                continue;
            }
            claimed.add(file);
            it.copy = copy;
            it.mime = "";
            items.add(it);
        }
        edit.apply();
        return items;
    }

    private static long statSize(ContentResolver cr, Uri uri) {
        try (ParcelFileDescriptor fd = cr.openFileDescriptor(uri, "r")) {
            return fd == null ? 0 : fd.getStatSize();
        } catch (IOException | RuntimeException e) {
            return 0;
        }
    }

    /** A photo Home can show (not a tiny icon or an animation), or a video the screen saver plays. */
    static boolean wanted(Item it) {
        if (it.name == null) return false;
        if (it.video) return Aerials.playable(it.name);
        String mime = it.mime == null ? "" : it.mime.toLowerCase(Locale.ROOT);
        if (!mime.startsWith("image/") || mime.contains("gif") || mime.contains("svg")) return false;
        return it.width <= 0 || it.height <= 0 || Math.max(it.width, it.height) >= 640;
    }

    /** The copy this original has: the one remembered, else a file in the folder with the same name and size. */
    private static File copyOf(File folder, Item it, Object saved, SharedPreferences.Editor edit) {
        if (folder == null) return null;
        if (saved instanceof String) {
            File copy = new File(folder, (String) saved);
            if (copy.isFile()) return copy;
            edit.remove(it.key);
        }
        File same = new File(folder, it.name);
        if (same.isFile() && same.length() == it.size) {
            edit.putString(it.key, it.name);
            return same;
        }
        return null;
    }

    /** The names in wallpapers/ that are copies of photos from the TV's storage. */
    static Set<String> photoNames(Context ctx) {
        Set<String> names = new HashSet<>();
        for (Map.Entry<String, ?> e : ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getAll().entrySet()) {
            if (e.getKey().startsWith(PHOTO) && e.getValue() instanceof String) names.add((String) e.getValue());
        }
        return names;
    }

    /** Each copy's file name, with the name its original has, extension and all. */
    static Map<String, String> originals(Context ctx, boolean video) {
        Map<String, String> names = new HashMap<>();
        String prefix = video ? VIDEO : PHOTO;
        for (Map.Entry<String, ?> e : ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getAll().entrySet()) {
            Item it = e.getKey().startsWith(prefix) && e.getValue() instanceof String ? parse(e.getKey()) : null;
            if (it != null) names.put((String) e.getValue(), it.name);
        }
        return names;
    }

    // ---- adding and taking out ----

    static boolean video(String key) {
        return key.startsWith(VIDEO);
    }

    static boolean busy(String key) {
        return BUSY.containsKey(key);
    }

    /** Percent of a running copy, -1 while a photo is made; null when none runs for this key. */
    static Integer progress(String key) {
        return BUSY.get(key);
    }

    /** Copies the item in the background; the listener hears how it goes. */
    static void add(Context ctx, Item item) {
        if (item.uri == null || BUSY.putIfAbsent(item.key, -1) != null) return;
        Context app = ctx.getApplicationContext();
        Handler main = new Handler(Looper.getMainLooper());
        COPIER.execute(() -> {
            int result;
            File copy = null;
            try {
                copy = item.video ? copyVideo(app, item, main) : copyPhoto(app, item);
                result = OK;
            } catch (NoSpace e) {
                result = NO_SPACE;
            } catch (IOException | RuntimeException | OutOfMemoryError e) {
                result = FAILED;
            }
            if (copy != null) {
                app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(item.key, copy.getName()).apply();
                if (!item.video) changed(app);
            }
            File done = copy;
            int r = result;
            main.post(() -> {
                BUSY.remove(item.key);
                if (done != null) item.copy = done;
                Listener l = listener;
                if (l != null) l.done(item.key, r, done);
            });
        });
    }

    /** Deletes the copy (never the original); true when it is gone. */
    static boolean remove(Context ctx, Item item) {
        File copy = item.copy;
        if (copy == null || busy(item.key)) return false;
        if (copy.exists() && !copy.delete()) return false;
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(item.key).apply();
        if (!item.video) {
            SharedPreferences s = ctx.getSharedPreferences(Config.SETTINGS_NAME, Context.MODE_PRIVATE);
            if (copy.getName().equals(s.getString(Config.WALLPAPER_CHOICE_KEY, null))) {
                s.edit().remove(Config.WALLPAPER_CHOICE_KEY).apply();   // it was pinned: the theme decides again
            }
            changed(ctx);
        }
        item.copy = null;
        return true;
    }

    /** Home rebuilds on its next resume, as for any Settings change. */
    private static void changed(Context ctx) {
        SharedPreferences s = ctx.getSharedPreferences(Config.SETTINGS_NAME, Context.MODE_PRIVATE);
        s.edit().putLong(Config.SETTINGS_REVISION_KEY, s.getLong(Config.SETTINGS_REVISION_KEY, 0) + 1).apply();
    }

    private static final class NoSpace extends IOException { }

    private static File ready(Context ctx, boolean video, long need) throws IOException {
        File folder = folder(ctx, video);
        if (folder == null) throw new IOException("no theme folder");
        if (!folder.isDirectory() && !folder.mkdirs()) throw new IOException("mkdirs");
        if (folder.getUsableSpace() < need + SPARE_BYTES) throw new NoSpace();
        return folder;
    }

    private static File copyVideo(Context ctx, Item item, Handler main) throws IOException {
        File folder = ready(ctx, true, item.size);
        File target = new File(folder, fileName(item.name, "video", extension(item.name), taken(folder)));
        // A dot first: Aerials leaves the file out until it is whole and renamed.
        File part = new File(folder, "." + target.getName() + ".part");
        try (InputStream in = ctx.getContentResolver().openInputStream(item.uri);
             FileOutputStream out = new FileOutputStream(part)) {
            if (in == null) throw new IOException("no stream");
            byte[] buffer = new byte[1 << 20];
            long done = 0;
            int last = -1;
            for (int n; (n = in.read(buffer)) > 0; ) {
                out.write(buffer, 0, n);
                done += n;
                int percent = item.size > 0 ? (int) Math.min(99, done * 100 / item.size) : -1;
                if (percent != last) {
                    last = percent;
                    BUSY.put(item.key, percent);
                    int p = percent;
                    main.post(() -> {
                        Listener l = listener;
                        if (l != null) l.progress(item.key, p);
                    });
                }
            }
            out.getFD().sync();
        } catch (IOException | RuntimeException e) {
            part.delete();
            throw e;
        }
        if (!part.renameTo(target)) {
            part.delete();
            throw new IOException("rename");
        }
        return target;
    }

    private static File copyPhoto(Context ctx, Item item) throws IOException {
        File folder = ready(ctx, false, MAX_PHOTO_BYTES);
        ContentResolver cr = ctx.getContentResolver();
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        try (InputStream in = cr.openInputStream(item.uri)) {
            if (in == null) throw new IOException("no stream");
            BitmapFactory.decodeStream(in, null, bounds);
        }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw new IOException("not a picture");
        int orientation = ExifInterface.ORIENTATION_NORMAL;
        try (InputStream in = cr.openInputStream(item.uri)) {
            if (in != null) {
                orientation = new ExifInterface(in).getAttributeInt(ExifInterface.TAG_ORIENTATION,
                        ExifInterface.ORIENTATION_NORMAL);
            }
        } catch (IOException | RuntimeException ignored) {
            // no EXIF: as it is
        }
        boolean turned = orientation >= ExifInterface.ORIENTATION_TRANSPOSE;   // 5 to 8 swap width and height
        int w = turned ? bounds.outHeight : bounds.outWidth, h = turned ? bounds.outWidth : bounds.outHeight;
        float scale = coverScale(w, h, SCREEN_W, SCREEN_H);
        String name = fileName(item.name, "photo", "jpg", taken(folder));
        File target = new File(folder, name), part = new File(folder, "." + name + ".part");
        try {
            if ("image/jpeg".equalsIgnoreCase(bounds.outMimeType) && scale >= 1f
                    && orientation <= ExifInterface.ORIENTATION_NORMAL && item.size <= MAX_PHOTO_BYTES) {
                // Small enough and upright already: the same bytes, so the copy matches its original exactly.
                try (InputStream in = cr.openInputStream(item.uri); FileOutputStream out = new FileOutputStream(part)) {
                    if (in == null) throw new IOException("no stream");
                    byte[] buffer = new byte[64 * 1024];
                    for (int n; (n = in.read(buffer)) > 0; ) out.write(buffer, 0, n);
                    out.getFD().sync();
                }
            } else {
                Bitmap upright = decodeUpright(cr, item.uri, bounds.outWidth, bounds.outHeight, orientation, scale);
                try (FileOutputStream out = new FileOutputStream(part)) {
                    if (!upright.compress(Bitmap.CompressFormat.JPEG, 90, out)) throw new IOException("encode");
                    out.getFD().sync();
                } finally {
                    upright.recycle();
                }
            }
        } catch (IOException | RuntimeException e) {
            part.delete();
            throw e;
        } catch (OutOfMemoryError e) {
            part.delete();
            throw new IOException("too large", e);
        }
        if (!part.renameTo(target)) {
            part.delete();
            throw new IOException("rename");
        }
        return target;
    }

    private static Bitmap decodeUpright(ContentResolver cr, Uri uri, int rawW, int rawH, int orientation, float scale)
            throws IOException {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inSampleSize = sampleSize(scale);
        Bitmap raw;
        try (InputStream in = cr.openInputStream(uri)) {
            if (in == null) throw new IOException("no stream");
            raw = BitmapFactory.decodeStream(in, null, o);
        }
        if (raw == null) throw new IOException("decode");
        Matrix m = new Matrix();
        m.setScale(Math.max(1, Math.round(rawW * scale)) / (float) raw.getWidth(),
                Math.max(1, Math.round(rawH * scale)) / (float) raw.getHeight());
        switch (orientation) {
            case ExifInterface.ORIENTATION_FLIP_HORIZONTAL: m.postScale(-1, 1); break;
            case ExifInterface.ORIENTATION_ROTATE_180: m.postRotate(180); break;
            case ExifInterface.ORIENTATION_FLIP_VERTICAL: m.postScale(1, -1); break;
            case ExifInterface.ORIENTATION_TRANSPOSE: m.postRotate(90); m.postScale(-1, 1); break;
            case ExifInterface.ORIENTATION_ROTATE_90: m.postRotate(90); break;
            case ExifInterface.ORIENTATION_TRANSVERSE: m.postRotate(-90); m.postScale(-1, 1); break;
            case ExifInterface.ORIENTATION_ROTATE_270: m.postRotate(-90); break;
            default: break;
        }
        Bitmap out = Bitmap.createBitmap(raw, 0, 0, raw.getWidth(), raw.getHeight(), m, true);
        if (out != raw) raw.recycle();
        return out;
    }

    // ---- thumbnails ----

    /**
     * A small picture of the item, about width wide: a photo's from the media index's own thumbnails (or the copy), a
     * video's from its first frame; null if there is none.
     */
    @SuppressWarnings("deprecation")
    static Bitmap thumbnail(Context ctx, Item item, int width, int height) {
        if (item.video) return scaled(videoFrame(ctx, item), width);
        try {
            ContentResolver cr = ctx.getContentResolver();
            if (item.uri != null) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) return cr.loadThumbnail(item.uri, new Size(width, height), null);
                return MediaStore.Images.Thumbnails.getThumbnail(cr, ContentUris.parseId(item.uri),
                        MediaStore.Images.Thumbnails.MINI_KIND, null);
            }
            if (item.copy == null) return null;
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(item.copy.getPath(), bounds);
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inSampleSize = bounds.outWidth > 0 ? sampleSize(width / (float) bounds.outWidth) : 1;
            o.inPreferredConfig = Bitmap.Config.RGB_565;
            return BitmapFactory.decodeFile(item.copy.getPath(), o);
        } catch (IOException | RuntimeException | OutOfMemoryError e) {
            return null;
        }
    }

    /** The bitmap no wider than width: a smaller copy, or the same one when it is narrow enough already. */
    static Bitmap scaled(Bitmap b, int width) {
        if (b == null || b.getWidth() <= width) return b;
        return Bitmap.createScaledBitmap(b, width, Math.max(1, Math.round(width * b.getHeight() / (float) b.getWidth())), true);
    }

    /** A video's first frame if it was taken before (quick), else null. */
    static Bitmap keptFrame(Context ctx, Item item) {
        File file = frameFile(ctx, item);
        return file.isFile() ? BitmapFactory.decodeFile(file.getPath()) : null;
    }

    /**
     * A video's first frame, {@link #FRAME_W} wide, kept in the cache folder for the next time. Taking it is slow on
     * this TV, which decodes it in software: up to a minute on one core, and a couple of hundred MB, for a 4K clip
     * (the middle, the frame the media index uses, takes longer still). So the caller takes one at a time, once.
     */
    static Bitmap videoFrame(Context ctx, Item item) {
        Bitmap kept = keptFrame(ctx, item);
        if (kept != null) return kept;
        MediaMetadataRetriever mmr = new MediaMetadataRetriever();
        try {
            if (item.copy != null) mmr.setDataSource(item.copy.getPath());
            else if (item.uri != null) mmr.setDataSource(ctx, item.uri);
            else return null;
            Bitmap frame = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1
                    ? mmr.getScaledFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, FRAME_W, FRAME_H)
                    : scaled(mmr.getFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC), FRAME_W);
            if (frame != null) keep(frame, frameFile(ctx, item));
            return frame;
        } catch (RuntimeException | OutOfMemoryError e) {
            return null;
        } finally {
            try {
                mmr.release();
            } catch (IOException | RuntimeException ignored) {
                // released already
            }
        }
    }

    /** Where a video's frame is kept: named by a hash of its key, the same file wherever the video is. */
    private static File frameFile(Context ctx, Item item) {
        long h = 0xcbf29ce484222325L;   // 64-bit FNV-1a
        for (int i = 0; i < item.key.length(); i++) {
            h ^= item.key.charAt(i);
            h *= 0x100000001b3L;
        }
        return new File(new File(ctx.getCacheDir(), "video-frames"), Long.toHexString(h) + ".jpg");
    }

    private static void keep(Bitmap frame, File file) {
        File dir = file.getParentFile(), part = new File(dir, file.getName() + ".part");
        if (dir == null || !(dir.isDirectory() || dir.mkdirs())) return;
        try (FileOutputStream out = new FileOutputStream(part)) {
            frame.compress(Bitmap.CompressFormat.JPEG, 85, out);
        } catch (IOException e) {
            part.delete();
            return;   // shown this time, taken again the next
        }
        if (!part.renameTo(file)) part.delete();
    }

    // ---- pure helpers (MediaImportsTest) ----

    /** An original by kind, size and name: the same file wherever it is, scanned by the media index or not. */
    static String key(boolean video, String name, long size) {
        return (video ? VIDEO : PHOTO) + size + "|" + name;
    }

    /** The item a key stands for: kind, size and name; null for a key this class did not write. */
    static Item parse(String key) {
        String[] parts = key == null ? new String[0] : key.split("\\|", 3);
        if (parts.length != 3 || !("i".equals(parts[0]) || "v".equals(parts[0])) || parts[2].isEmpty()) return null;
        Item it = new Item();
        try {
            it.size = Long.parseLong(parts[1]);
        } catch (NumberFormatException e) {
            return null;
        }
        it.video = "v".equals(parts[0]);
        it.name = parts[2];
        it.key = key;
        it.folder = "";
        return it;
    }

    /**
     * The copy's file name: the original's, kept to letters, digits, '-' and '_' as a theme's collection names are
     * (ThemeFiles), else {@code fallback}; with "-2", "-3" and on after a name already in {@code taken}
     * (lower case: the TV's storage does not tell case apart).
     */
    static String fileName(String original, String fallback, String extension, Collection<String> taken) {
        String base = stem(original == null ? "" : original)
                .replaceAll("[^A-Za-z0-9_-]+", "-").replaceAll("-{2,}", "-").replaceAll("^[-_]+|[-_]+$", "");
        if (base.length() > 48) base = base.substring(0, 48).replaceAll("[-_]+$", "");
        if (base.isEmpty()) base = fallback;
        String name = base + "." + extension;
        for (int n = 2; taken.contains(name.toLowerCase(Locale.ROOT)); n++) name = base + "-" + n + "." + extension;
        return name;
    }

    /** The name without its extension. */
    static String stem(String name) {
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    /** The extension in lower case, "mp4" when there is none. */
    static String extension(String name) {
        int dot = name.lastIndexOf('.');
        return dot > 0 && dot < name.length() - 1 ? name.substring(dot + 1).toLowerCase(Locale.ROOT) : "mp4";
    }

    /** How much to shrink a picture so it still covers the screen; 1 when it is no larger. */
    static float coverScale(int width, int height, int screenW, int screenH) {
        if (width <= 0 || height <= 0) return 1f;
        return Math.min(1f, Math.max(screenW / (float) width, screenH / (float) height));
    }

    /** The largest power of two to decode at that still gives at least {@code scale} of the size. */
    static int sampleSize(float scale) {
        int sample = 1;
        if (scale <= 0f) return sample;
        while (sample * 2 <= 1f / scale) sample *= 2;
        return sample;
    }

    /** 4K, 1080p, 720p or width×height, from the longer and the shorter side. */
    static String resolution(int width, int height) {
        if (width <= 0 || height <= 0) return "";
        int longer = Math.max(width, height), shorter = Math.min(width, height);
        if (longer >= 3840 || shorter >= 2160) return "4K";
        if (longer >= 1920 || shorter >= 1080) return "1080p";
        if (longer >= 1280 || shorter >= 720) return "720p";
        return width + "×" + height;
    }

    private static Set<String> taken(File folder) {
        Set<String> names = new HashSet<>();
        String[] list = folder.list();
        if (list != null) for (String n : list) names.add(n.toLowerCase(Locale.ROOT));
        return names;
    }

    private static String trimSlash(String path) {
        if (path == null) return "";
        String p = path;
        while (p.endsWith("/")) p = p.substring(0, p.length() - 1);
        return p;
    }
}

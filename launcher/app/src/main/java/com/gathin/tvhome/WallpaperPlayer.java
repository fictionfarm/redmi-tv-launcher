package com.gathin.tvhome;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.TransitionDrawable;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;

import java.io.File;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Displays and rotates a theme's local wallpaper images while Home is visible. */
final class WallpaperPlayer {
    private final FrameLayout root;
    private final ImageView image;
    private final int backgroundColor;
    private final List<File> files;
    private final long interval;
    private final String order;
    private final SharedPreferences preferences;
    private final ExecutorService decoder = Executors.newSingleThreadExecutor();
    private final Random random = new Random();
    private final int width;
    /** config wallpaper_true_color: ARGB_8888 instead of RGB_565. */
    private final Bitmap.Config bitmapConfig;
    private final int height;
    /** wallpaper_dim as an ARGB black, painted into each picture once instead of a full-screen shade view. */
    private final int dimColor;
    /** The picture on screen, released once the next one has been drawn. */
    private Bitmap current;
    /**
     * grid_blur: the picture blurred and darkened, shown over it while focus is below the dock, as tvOS softens its top
     * shelf when you move into the grid. A few dozen pixels across, stretched over the screen by the GPU's filtering,
     * which reads as a blur without the cost of one; null when off.
     */
    private final ImageView soft;
    /** photo_home: grid_blur is a real blur (Blur), the caption sits at the top left, a rotation crossfades. */
    private final boolean photo;
    /** photo_home with animations: a new picture fades in over the last one instead of replacing it. */
    private final boolean crossfade;
    /** liquid_glass (or photo_home's blur): each picture also gets its blurred screen copy, published to Backdrop. */
    private final boolean glass;
    static final int CROSSFADE_MS = 1400;
    /** The caption follows the status pill: hidden while focus is in the rows below the dock. */
    private boolean captionShown = true;
    /** The current picture's blurred copies: what the glass sees on the dock, and under the softened grid. */
    private Bitmap glassNow, softNow, frostNow;
    private boolean softShown;
    /** The softened picture is fully shown, so the sharp one under it need not draw. */
    private boolean softFull;
    /** An opaque top shelf covers both pictures (setCovered). */
    private boolean covered;
    private boolean active;
    private boolean closed;
    private boolean loading;
    private String displayed = "";
    /** wallpaper_captions: the shown picture's name from wallpapers/captions.txt; null when off or there are none. */
    private final TextView caption;
    private final Map<String, String> names;
    /** wallpaper_moods: the collection's groups by time of day; empty rotates through all of it. */
    private final Map<String, Set<String>> moods;
    /** config.xml latitude and longitude for the sun's times, and today's {sunrise, sunset} once worked out. */
    private final String latitude, longitude;
    private LocalDate sunDay;
    private int[] sun;

    WallpaperPlayer(Context context, FrameLayout root, Config config) {
        this.root = root;
        backgroundColor = config.backgroundColor;
        files = new ArrayList<>(config.wallpapers);
        interval = config.wallpaperRotationMinutes * 60_000L;
        bitmapConfig = config.wallpaperTrueColor ? Bitmap.Config.ARGB_8888 : Bitmap.Config.RGB_565;
        // The dim is painted into the picture (decode), so no full-screen shade layer is drawn on every frame.
        dimColor = config.wallpaperDim > 0 ? (config.wallpaperDim * 255 / 100) << 24 : 0;
        order = config.wallpaperOrder;
        preferences = context.getSharedPreferences("wallpaper_rotation", Context.MODE_PRIVATE);
        moods = config.wallpaperMoods;
        latitude = moods.isEmpty() ? "" : context.getString(R.string.latitude);
        longitude = moods.isEmpty() ? "" : context.getString(R.string.longitude);
        // Playback state belongs to one collection. Changing the collection starts from its first
        // picture instead of resuming a filename that belonged to the previous one.
        String collection = collectionKey(files);
        if (!collection.equals(preferences.getString("collection", ""))) {
            preferences.edit().putString("collection", collection)
                    .remove("image").remove("changed").apply();
        }
        DisplayMetrics metrics = context.getResources().getDisplayMetrics();
        width = metrics.widthPixels;
        height = metrics.heightPixels;
        photo = config.photoHome;
        crossfade = photo && config.animations && !config.reducedMotion;
        glass = config.liquidGlass || (photo && config.gridBlur);
        image = new ImageView(context);
        image.setScaleType(ImageView.ScaleType.CENTER_CROP);
        image.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        names = config.wallpaperCaptions && config.wallpaperEnabled && !files.isEmpty()
                ? WallpaperCaptions.read(files.get(0).getParentFile()) : Collections.emptyMap();
        caption = names.isEmpty() ? null : makeCaption(context, root, photo);
        boolean pictures = config.wallpaperEnabled && !files.isEmpty();
        soft = pictures && config.gridBlur ? new ImageView(context) : null;
        if (soft != null) {
            soft.setScaleType(ImageView.ScaleType.CENTER_CROP);
            soft.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            soft.setAlpha(0f);
            // One bitmap: apply its alpha while drawing instead of through a full-screen offscreen buffer.
            soft.forceHasOverlappingRendering(false);
            soft.setVisibility(View.INVISIBLE);   // never GONE: switching out of GONE lays the screen out again
        }
        if (pictures) {
            root.addView(image, 0, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            // Right over the picture, under everything the launcher draws on it.
            if (soft != null) root.addView(soft, 1, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            showFirst();
        }
    }

    /**
     * The picture Home opens with is decoded right here, on the main thread, as the single wallpaper always was:
     * Home's first frame already has it instead of drawing the plain colour and the picture popping in later.
     * Only the later changes of a rotation decode in the background.
     */
    private void showFirst() {
        String previous = preferences.getString("image", "");
        List<File> playable = playable();
        File first = WallpaperRotation.find(playable, previous);
        if (first == null) first = WallpaperRotation.pick(playable, previous, order, random);
        while (first != null) {
            Decoded bitmap = decode(first);
            if (bitmap != null) {
                show(bitmap);
                // The picture covers the whole screen: the root's plain colour under it is overdraw.
                root.setBackground(null);
                displayed = first.getName();
                showCaption(false);
                if (!displayed.equals(previous)) {
                    preferences.edit().putString("image", displayed)
                            .putLong("changed", System.currentTimeMillis()).apply();
                }
                return;
            }
            files.remove(first);   // unreadable or over 4K: try another, or keep the plain colour
            playable = playable();
            first = WallpaperRotation.pick(playable, previous, order, random);
        }
    }

    void start() {
        active = true;
        update();
    }

    void stop() {
        active = false;
    }

    /** Drops the wallpaper texture when Home is hidden and Android asks the process to free memory. */
    void releaseForMemoryPressure() {
        if (current == null) return;
        image.setImageDrawable(null);
        if (soft != null) soft.setImageDrawable(null);
        // The renderer may still have a queued frame that references this hardware bitmap. Drop our references and
        // let Android reclaim its native buffer after rendering releases it instead of recycling it mid-frame.
        current = null;
        publishBackdrop(0);   // the glass lets go of it too, and looks through the light copy until Home is back
        displayed = "";
        root.setBackgroundColor(backgroundColor);
    }

    /** The pictures the rotation picks from now: wallpaper_moods' group for the time of day, or the whole collection. */
    private List<File> playable() {
        if (moods.isEmpty()) return files;
        LocalDateTime now = LocalDateTime.now();
        if (!now.toLocalDate().equals(sunDay)) {
            sunDay = now.toLocalDate();
            sun = WallpaperMood.sun(sunDay, latitude, longitude, ZoneId.systemDefault());
        }
        return WallpaperMood.select(files, moods, WallpaperMood.timeOfDay(now.getHour() * 60 + now.getMinute(), sun[0], sun[1]));
    }

    void close() {
        active = false;
        closed = true;
        decoder.shutdownNow();
    }

    void update() {
        if (!active || closed || loading || files.isEmpty()) return;
        String previous = preferences.getString("image", "");
        // A picture outside the time of day's group (the group changed) is replaced at once, not after the interval.
        List<File> playable = playable();
        File selected = WallpaperRotation.find(playable, previous);
        long changed = preferences.getLong("changed", 0);
        if (selected == null || WallpaperRotation.due(changed, System.currentTimeMillis(), interval)) {
            selected = WallpaperRotation.pick(playable, previous, order, random);
        }
        if (selected == null || selected.getName().equals(displayed)) return;
        File next = selected;
        loading = true;
        decoder.execute(() -> {
            Decoded bitmap = decode(next);
            root.post(() -> {
                loading = false;
                if (closed || !active) {
                    if (bitmap != null) bitmap.full.recycle();
                    return;
                }
                if (bitmap == null) {
                    files.remove(next);
                    Log.w("TvHome.Wallpaper", "Skipping unreadable image: " + next.getName());
                    update();
                    return;
                }
                show(bitmap);
                displayed = next.getName();
                showCaption(true);
                if (!displayed.equals(previous) || changed == 0) {
                    preferences.edit().putString("image", displayed)
                            .putLong("changed", System.currentTimeMillis()).apply();
                }
            });
        });
    }

    /**
     * Small light text under the top-right buttons, above everything else and never focusable. It sits a gap
     * below the buttons' row rather than flush against it; the offset is fixed, so a taller top bar (font scale,
     * an extra date line) eats into that gap — and it has to stay clear of the clock block and of the tiles.
     */
    private static TextView makeCaption(Context context, FrameLayout root, boolean photo) {
        float dp = context.getResources().getDisplayMetrics().density;
        TextView text = new TextView(context);
        text.setTextSize(TypedValue.COMPLEX_UNIT_SP, photo ? 16 : 15);
        text.setTextColor(photo ? 0xD1FFFFFF : 0xD9FFFFFF);
        if (photo) text.setLetterSpacing(0.04f);
        text.setShadowLayer(6 * dp, 0, dp, photo ? 0x8C000000 : 0xCC000000);
        // Room for the shadow (6 dp of blur, 1 dp down) inside the view: Home's root, and the layer a fade draws
        // through, cut everything at the view's edges, which left a hard-edged dark box around the text. The
        // margins below take the padding back, so the text stays where it was.
        int pad = Math.round(8 * dp);
        text.setPadding(pad, pad, pad, pad);
        text.setSingleLine(true);
        text.setEllipsize(TextUtils.TruncateAt.END);
        text.setMaxWidth(Math.round(520 * dp) + 2 * pad);
        text.setFocusable(false);
        text.setAlpha(0f);
        try {
            text.setTypeface(UiFont.get(context, R.string.font_regular));
        } catch (Exception ignored) {
            // the system font is fine
        }
        FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, photo ? Gravity.TOP | Gravity.START : Gravity.TOP | Gravity.END);
        if (photo) {
            // Level with the status pill at the top right (alignCaption), as far in from the left as it is from the right.
            params.topMargin = Math.round(39 * dp) - pad;
            params.setMarginStart(Math.round(58 * dp) - pad);
        } else {
            params.topMargin = Math.round(137 * dp) - pad;
            params.setMarginEnd(Math.round(62 * dp) - pad);
        }
        root.addView(text, params);
        return text;
    }

    /**
     * photo_home: keeps the caption's middle on the middle of the status pill's date and time (the pill, or a line of
     * its card), whatever either one's font makes them.
     */
    void alignCaption(View clock) {
        if (caption == null || !photo || clock == null) return;
        View.OnLayoutChangeListener align = (v, l, t, r, b, ol, ot, or, ob) -> {
            if (clock.getHeight() == 0 || caption.getHeight() == 0) return;
            float middle = clock.getHeight() / 2f;
            for (View at = clock; at != null && at != root; at = parent(at)) middle += at.getTop();
            caption.setTranslationY(middle - caption.getHeight() / 2f - caption.getTop());
        };
        for (View at = clock; at != null && at != root; at = parent(at)) at.addOnLayoutChangeListener(align);
        caption.addOnLayoutChangeListener(align);
    }

    private static View parent(View v) {
        return v.getParent() instanceof View ? (View) v.getParent() : null;
    }

    /** Shows or hides the caption with the status pill (photo_home); its name still changes while it is hidden. */
    void setCaptionShown(boolean shown, boolean animate) {
        if (caption == null || shown == captionShown) return;
        captionShown = shown;
        float to = shown && names.get(displayed) != null ? 1f : 0f;
        caption.animate().cancel();
        if (animate) caption.animate().alpha(to).setDuration(shown ? 320 : 160).start();
        else caption.setAlpha(to);
    }

    /** The displayed picture's name, faded across a change; a picture without a name hides the caption. */
    private void showCaption(boolean fade) {
        if (caption == null) return;
        String name = names.get(displayed);
        caption.animate().cancel();
        if (name == null) {
            caption.setAlpha(0f);
            return;
        }
        caption.setContentDescription(name);
        if (!captionShown) {
            caption.setText(name);
            caption.setAlpha(0f);
            return;
        }
        if (!fade || caption.getAlpha() == 0f) {
            caption.setText(name);
            caption.setAlpha(1f);
            return;
        }
        caption.animate().alpha(0f).setDuration(250).withEndAction(() -> {
            caption.setText(name);
            caption.animate().alpha(1f).setDuration(350).start();
        }).start();
    }

    /** Names plus sizes: enough to notice a different collection without hashing every image. */
    private static String collectionKey(List<File> images) {
        StringBuilder key = new StringBuilder();
        for (File file : images) key.append(file.getName()).append(':').append(file.length()).append(';');
        return key.toString();
    }

    /** Puts a picture on screen and releases the previous one after a frame has drawn the new one. */
    private void show(Decoded decoded) {
        Bitmap bitmap = decoded.full;
        Bitmap old = current;
        current = bitmap;
        // The wallpaper covers the whole root; avoid drawing the fallback colour under it.
        root.setBackground(null);
        boolean fade = crossfade && old != null && old != bitmap && image.isShown();
        if (fade) {
            // The new picture fades in over the old one, which stays opaque under it: no dip to dark in between.
            fadeTo(image, new BitmapDrawable(image.getResources(), old), bitmap);
        } else {
            image.setImageBitmap(bitmap);
        }
        boolean softFade = false;
        if (soft != null) {
            Drawable was = soft.getDrawable();
            softFade = crossfade && was != null && decoded.soft != null && soft.isShown();
            if (softFade) fadeTo(soft, was, decoded.soft);
            else soft.setImageBitmap(decoded.soft);
        }
        glassNow = decoded.glass;
        softNow = decoded.soft;
        frostNow = decoded.frost;
        // The glass fades with whichever picture it looks through: the softened one while it is shown.
        publishBackdrop((softShown && softNow != null ? softFade : fade) ? CROSSFADE_MS : 0);
        if (old != null && old != bitmap) image.postDelayed(old::recycle, fade ? CROSSFADE_MS + 600 : 500);
    }

    /** Crossfades a picture view from what it shows to {@code next}, then leaves it holding {@code next} alone. */
    private static void fadeTo(ImageView view, Drawable from, Bitmap next) {
        if (from instanceof TransitionDrawable) {
            TransitionDrawable running = (TransitionDrawable) from;
            from = running.getDrawable(running.getNumberOfLayers() - 1);
        }
        BitmapDrawable to = new BitmapDrawable(view.getResources(), next);
        TransitionDrawable t = new TransitionDrawable(new Drawable[]{from, to});
        view.setImageDrawable(t);
        t.startTransition(CROSSFADE_MS);
        view.postDelayed(() -> {
            if (view.getDrawable() == t) view.setImageBitmap(next);
        }, CROSSFADE_MS + 100);
    }

    /**
     * grid_blur: shows the softened picture (focus went below the dock) or takes it away (back on the dock), fading
     * over a third of a second, or at once without animations.
     */
    void setSoftened(boolean on, boolean animate) {
        if (soft == null || on == softShown) return;
        softShown = on;
        publishBackdrop(animate ? (on ? 360 : 260) : 0);
        soft.animate().cancel();
        // The sharp picture draws again before the softened one starts to clear off it.
        softFull = false;
        updateImage();
        if (on) soft.setVisibility(covered ? View.INVISIBLE : View.VISIBLE);
        if (!animate) {
            soft.setAlpha(on ? 1f : 0f);
            if (!on) soft.setVisibility(View.INVISIBLE);
            softFull = on;
            updateImage();
            return;
        }
        // Once the softened picture is opaque over the whole screen, the sharp one stops drawing under it.
        soft.animate().alpha(on ? 1f : 0f).setDuration(on ? 360 : 260)
                .withEndAction(() -> {
                    if (!softShown) soft.setVisibility(View.INVISIBLE);
                    softFull = softShown;
                    updateImage();
                }).start();
    }

    /**
     * liquid_glass: what is behind the glass now, lightly blurred, frosted and as the screen shows it (the picture
     * itself, for clear glass). Under the softened grid all three are the darker blur the screen shows there, which is
     * frosted already.
     */
    private void publishBackdrop(int fadeMs) {
        if (!glass) return;
        if (softShown && softNow != null) Backdrop.publish(softNow, softNow, softNow, fadeMs);
        else if (glassNow != null) Backdrop.publish(glassNow, frostNow, current, fadeMs);
    }

    /** The sharp picture draws unless an opaque shelf or the fully shown softened picture covers it. */
    private void updateImage() {
        int v = covered || softFull ? View.INVISIBLE : View.VISIBLE;
        if (image.getVisibility() != v) image.setVisibility(v);
    }

    /**
     * An opaque top shelf covers the screen (MainActivity.setBackdropCovered): the pictures stop drawing under it,
     * and come back as they were before it fades.
     */
    void setCovered(boolean covered) {
        this.covered = covered;
        updateImage();
        if (soft != null) soft.setVisibility(!covered && softShown ? View.VISIBLE : View.INVISIBLE);
    }

    /** A decoded picture and, for grid_blur, its softened copy (or null). */
    private static final class Decoded {
        final Bitmap full;
        final Bitmap soft;
        /** The screen-shaped blurred copy for Backdrop (liquid_glass), or null. */
        final Bitmap glass;
        /** The same frosted, for Backdrop's panels (liquid_glass), or null. */
        final Bitmap frost;

        Decoded(Bitmap full, Bitmap soft, Bitmap glass, Bitmap frost) {
            this.full = full;
            this.soft = soft;
            this.glass = glass;
            this.frost = frost;
        }
    }

    /**
     * photo_home: the picture as the screen shows it, a quarter across and blurred lightly, for the glass to look
     * through (Backdrop); null on failure.
     */
    private Bitmap glassCopy(Bitmap picture) {
        try {
            Bitmap out = Blur.screenCopy(picture, width, height, Math.max(1, width / 4), Math.max(1, height / 4));
            Blur.box(out, 2, 3);
            return out;
        } catch (Exception | OutOfMemoryError failure) {
            return null;
        }
    }

    /**
     * liquid_glass: the glass copy at half its size and blurred far more (about 16 dp, as Apple's regular glass frosts),
     * for the panels that carry text. An eighth of the screen across: stretched back by the GPU, still a smooth blur.
     */
    private static Bitmap frostFromGlass(Bitmap glassCopy) {
        try {
            Bitmap small = Bitmap.createScaledBitmap(glassCopy, Math.max(1, glassCopy.getWidth() / 2),
                    Math.max(1, glassCopy.getHeight() / 2), true);
            Bitmap out = small.isMutable() && small.getConfig() == Bitmap.Config.ARGB_8888 && small != glassCopy ? small
                    : small.copy(Bitmap.Config.ARGB_8888, true);
            if (out != small && small != glassCopy) small.recycle();
            Blur.box(out, 3, 3);
            return out;
        } catch (Exception | OutOfMemoryError failure) {
            return null;
        }
    }

    /** photo_home's grid_blur: the frosted copy darkened, so the rows below the dock read over it. */
    private static Bitmap softFromFrost(Bitmap frost) {
        try {
            Bitmap out = frost.copy(Bitmap.Config.ARGB_8888, true);
            if (out == null) return null;
            new Canvas(out).drawColor(0x7A000000);
            return out;
        } catch (Exception | OutOfMemoryError failure) {
            return null;
        }
    }

    /**
     * The picture at a few dozen pixels across, darkened. Two filtered steps down, so every small pixel averages a
     * patch of the picture rather than sampling a few of its pixels; stretched back over the screen it is a soft blur.
     */
    private static Bitmap soften(Bitmap picture) {
        try {
            int w = picture.getWidth(), h = picture.getHeight();
            Bitmap half = Bitmap.createScaledBitmap(picture, Math.max(1, w / 8), Math.max(1, h / 8), true);
            Bitmap small = Bitmap.createScaledBitmap(half, 48, Math.max(1, Math.round(48f * h / w)), true);
            if (half != small && half != picture) half.recycle();
            Bitmap out = small.isMutable() && small.getConfig() == Bitmap.Config.ARGB_8888 ? small
                    : small.copy(Bitmap.Config.ARGB_8888, true);
            if (out != small) small.recycle();
            new Canvas(out).drawColor(0x8C000000);
            return out;
        } catch (Exception | OutOfMemoryError failure) {
            return null;
        }
    }

    private Decoded decode(File file) {
        try {
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(file.getPath(), options);
            int width = options.outWidth, height = options.outHeight;
            if (width <= 0 || height <= 0) return null;
            int sample = WallpaperSize.sampleSize(width, height, this.width, this.height);
            if (!WallpaperSize.accepted(width / sample, height / sample)) return null;
            options.inJustDecodeBounds = false;
            options.inSampleSize = sample;
            int[] scale = WallpaperSize.coverScale(width / sample, height / sample, this.width, this.height);
            if (scale != null) {
                options.inScaled = true;
                options.inDensity = scale[0];
                options.inTargetDensity = scale[1];
            }
            options.inPreferredConfig = bitmapConfig;
            options.inMutable = dimColor != 0;
            Bitmap decoded = BitmapFactory.decodeFile(file.getPath(), options);
            if (decoded == null) return null;
            if (dimColor != 0) new Canvas(decoded).drawColor(dimColor);
            Bitmap glassy = glass ? glassCopy(decoded) : null;
            Bitmap frosty = glassy != null ? frostFromGlass(glassy) : null;
            Bitmap softened = soft == null ? null : photo && frosty != null ? softFromFrost(frosty) : soften(decoded);
            // One copy in GPU memory instead of a software bitmap plus its texture; the decode stays off the UI
            // thread for rotations, and Home's return no longer uploads 4-8 MB to the GPU.
            Bitmap gpu = decoded.copy(Bitmap.Config.HARDWARE, false);
            if (gpu == null) return new Decoded(decoded, softened, glassy, frosty);
            decoded.recycle();
            return new Decoded(gpu, softened, glassy, frosty);
        } catch (Exception | OutOfMemoryError failure) {
            return null;
        }
    }
}

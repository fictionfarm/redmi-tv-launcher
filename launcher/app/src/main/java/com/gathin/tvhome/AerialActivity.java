package com.gathin.tvhome;

import android.annotation.TargetApi;
import android.app.Activity;
import android.content.Intent;
import android.media.MediaPlayer;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Choreographer;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.SurfaceControl;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.WindowManager;
import android.widget.TextView;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * The aerial screensaver: the videos in the theme's aerials/ folder (see {@link Aerials}) in a shuffled loop,
 * silent, each dissolving straight into the next with no black between them. The next clip is prepared on
 * the other of two video layers a few seconds before the current one ends, starts for the last second or so,
 * and the upper layer's surface fades in or out over it. The fade sets the surface's own alpha frame by frame:
 * a SurfaceView's view alpha never reaches a surface placed under the window, and view animations follow the
 * system animator scale, which this firmware changes. If a second decoder is refused (or before Android 10,
 * where the surface cannot be faded), it falls back to one layer and cuts from clip to clip. The place's name
 * shows in the lower left for the first seconds of each clip. Left and right move to the previous or next
 * video; any other key returns to Home. Like ClockActivity it only starts from Home (or as a preview), so it
 * never covers another app or HDMI.
 */
public class AerialActivity extends Activity {
    /**
     * Off on this TV (MiTV-ASTR0, Amlogic T963D4): two 4K decoders at once take 2 x 160 MB of codec memory, the
     * second is sometimes refused, and twice that was followed within minutes by a kernel panic and reboot. With
     * it off, one decoder plays at a time: the next clip is loaded when the current one ends, holding its last
     * frame meanwhile, so it is a cut with no black.
     */
    private static final boolean DISSOLVE = false;
    /** The black shade lifts once, when the screensaver opens; clips never pass through black. */
    private static final long OPEN_FADE_MS = 1200;
    private static final long BLEND_MS = 1200;
    private static final long SKIP_BLEND_MS = 500;
    /** The hand-over starts this much earlier again, for the next clip's first frame, so the dissolve ends
     *  as the current clip does rather than on its frozen last frame. */
    private static final long FIRST_FRAME_LEAD_MS = 250;
    /** How long before the current clip ends the next one is prepared. */
    private static final long PREPARE_LEAD_MS = 3500;
    /** The clip that was handed over from is released only this long after it left the screen: released while
     *  its frame is still on a video plane, its decoder's memory stays held and the next decoder is refused. */
    private static final long RETIRE_MS = 600;
    /** Go on anyway when a decoder never reports its first frame. */
    private static final long REVEAL_FALLBACK_MS = 2000;
    private static final long CAPTION_DELAY_MS = 1000;
    private static final long CAPTION_FADE_MS = 900;
    private static final long CAPTION_HOLD_MS = 6000;
    private static final String PREFS = "aerials";
    private static final String LAST = "last";
    private static final String TAG = "AerialSaver";

    private final Handler handler = new Handler(Looper.getMainLooper());
    private View shade;
    private View caption;
    private TextView place;
    private TextView detail;
    private List<File> order;
    private Map<String, String> names;

    private Layer lower;
    private Layer upper;
    /** The layer on screen, and the one being made ready to follow it (or null). */
    private Layer current;
    private Layer next;
    private int step = 1;
    private int failures;
    private boolean resumed;
    private boolean opened;
    /** A second decoder was refused: one layer, cutting from clip to clip. */
    private boolean single;
    private boolean blending;
    /** The hand-over should start as soon as the next clip is prepared. */
    private boolean blendWanted;
    private long blendMs = BLEND_MS;
    private int loads;
    /** The upper layer's surface alpha, set through a SurfaceControl transaction (kept as Object for API 26). */
    private float upperAlpha;
    private Object upperTx;
    private Choreographer.FrameCallback fadeFrame;

    private final Runnable prepareTask = this::prepareNext;
    private final Runnable blendTask = () -> startBlend(BLEND_MS);
    private final Runnable fadeFallback = this::beginFade;
    private final Runnable openFallback = this::open;
    private final Runnable captionOut = () -> caption.animate().alpha(0f).setStartDelay(0)
            .setDuration(CAPTION_FADE_MS).withLayer();
    private Runnable captionTask;

    /** One of the two video layers, with the player for the clip it holds. */
    private final class Layer implements SurfaceHolder.Callback {
        final SurfaceView view;
        MediaPlayer player;
        File clip;
        int index = -1;
        /** Which load the player's callbacks belong to; a callback from an earlier one is ignored. */
        int token;
        boolean surfaceReady;
        boolean prepared;
        boolean started;
        boolean rendering;
        /** A load waiting for this layer's surface. */
        int pendingIndex = -1;

        Layer(SurfaceView view) {
            this.view = view;
            view.getHolder().addCallback(this);
        }

        boolean live(int t) {
            return t == token && player != null;
        }

        void release() {
            token = ++loads;
            if (player != null) {
                player.release();
                player = null;
            }
            clip = null;
            index = -1;
            prepared = started = rendering = false;
            pendingIndex = -1;
        }

        @Override
        public void surfaceCreated(SurfaceHolder holder) {
            surfaceReady = true;
            if (this == upper) setUpperAlpha(current == upper ? 1f : 0f);   // hidden until it fades in
            if (pendingIndex >= 0) {
                int i = pendingIndex;
                pendingIndex = -1;
                load(this, i);
            } else if (this == lower && resumed && current == null) {
                begin();
            }
        }

        @Override
        public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) { }

        @Override
        public void surfaceDestroyed(SurfaceHolder holder) {
            surfaceReady = false;
            if (this == lower) {
                releaseAll();
            } else if (player != null) {   // the upper layer went away under its clip: drop that hand-over
                if (current == this) {
                    releaseAll();
                } else {
                    dropNext();
                }
            }
        }
    }

    @Override
    protected void attachBaseContext(android.content.Context base) {
        super.attachBaseContext(LauncherLocale.wrap(base));   // locale
    }

    @Override
    @SuppressWarnings("deprecation")
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        List<File> clips = Aerials.clips(this);
        if (clips.isEmpty()) {
            startActivity(new Intent(this, ClockActivity.class));
            finish();
            return;
        }
        UiFont.install(this);
        setContentView(R.layout.activity_aerial);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN
                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE);
        SurfaceView top = findViewById(R.id.aerialVideoTop);
        top.setZOrderMediaOverlay(true);   // above the lower layer, still under the caption and the shade
        lower = new Layer(findViewById(R.id.aerialVideo));
        upper = new Layer(top);
        if (!DISSOLVE || Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {   // one layer, cuts
            single = true;
            top.setVisibility(View.GONE);
        }
        shade = findViewById(R.id.aerialShade);
        caption = findViewById(R.id.aerialCaption);
        place = findViewById(R.id.aerialPlace);
        detail = findViewById(R.id.aerialDetail);
        names = WallpaperCaptions.read(Aerials.folder(this));

        order = new ArrayList<>(clips);
        Collections.shuffle(order);
        // Not the same video the last screensaver started with.
        String last = getSharedPreferences(PREFS, MODE_PRIVATE).getString(LAST, null);
        if (order.size() > 1 && order.get(0).getName().equals(last)) Collections.swap(order, 0, 1);
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        if (lower != null && lower.surfaceReady && current == null) begin();
    }

    @Override
    protected void onPause() {
        resumed = false;
        releaseAll();
        super.onPause();
        finish();   // never left behind in the back stack
    }

    @Override
    protected void onDestroy() {
        releaseAll();
        super.onDestroy();
    }

    private void begin() {
        if (!resumed || order == null) return;
        current = lower;
        load(lower, 0);
    }

    private int wrap(int i) {
        int n = order.size();
        return ((i % n) + n) % n;
    }

    /** Loads clip i on the layer; it starts when prepared if the layer is on screen, or when the hand-over starts. */
    private void load(Layer layer, int i) {
        if (!resumed || order == null) return;
        if (layer.player != null) layer.release();
        if (!layer.surfaceReady) {   // the upper layer is coming back: load when its surface is there
            layer.pendingIndex = i;
            if (layer.view.getVisibility() != View.VISIBLE) layer.view.setVisibility(View.VISIBLE);
            return;
        }
        final int t = layer.token = ++loads;
        layer.index = wrap(i);
        layer.clip = order.get(layer.index);
        log("load " + name(layer) + " " + layer.clip.getName());
        layer.prepared = layer.started = layer.rendering = false;
        MediaPlayer mp = new MediaPlayer();
        layer.player = mp;
        mp.setOnPreparedListener(p -> prepared(layer, t));
        mp.setOnInfoListener((p, what, extra) -> {
            if (what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) rendering(layer, t);
            return false;
        });
        mp.setOnCompletionListener(p -> completed(layer, t));
        mp.setOnErrorListener((p, what, extra) -> {
            log("error " + name(layer) + " what=" + what + " extra=" + extra);
            failed(layer, t);
            return true;
        });
        try {
            mp.setDisplay(layer.view.getHolder());
            mp.setDataSource(layer.clip.getPath());
            mp.setVolume(0f, 0f);
            mp.prepareAsync();
        } catch (Exception e) {
            handler.post(() -> failed(layer, t));
        }
    }

    private void prepared(Layer layer, int t) {
        if (!layer.live(t)) return;
        layer.prepared = true;
        log("prepared " + name(layer));
        layer.player.setVideoScalingMode(MediaPlayer.VIDEO_SCALING_MODE_SCALE_TO_FIT_WITH_CROPPING);
        if (layer == current && !layer.started) {
            play(layer);
            if (!opened) handler.postDelayed(openFallback, REVEAL_FALLBACK_MS);
            else scheduleCaption(layer);   // a cut on one layer: name the place again
        } else if (layer == next && blendWanted) {
            startBlend(blendMs);
        }
    }

    /** Starts the current layer's clip and plans the next one around its end. */
    private void play(Layer layer) {
        log("start " + name(layer) + " " + layer.clip.getName());
        layer.player.start();
        layer.started = true;
        failures = 0;
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString(LAST, layer.clip.getName()).apply();
        planAhead(layer);
    }

    private void planAhead(Layer layer) {
        handler.removeCallbacks(prepareTask);
        handler.removeCallbacks(blendTask);
        int duration = layer.player.getDuration();
        if (duration <= 0) return;   // unknown length: the hand-over starts when the clip completes
        long left = duration - layer.player.getCurrentPosition();
        if (!single) handler.postDelayed(prepareTask, Math.max(0, left - PREPARE_LEAD_MS));
        handler.postDelayed(blendTask, Math.max(0, left - BLEND_MS - FIRST_FRAME_LEAD_MS));
    }

    private void rendering(Layer layer, int t) {
        if (!layer.live(t) || layer.rendering) return;
        layer.rendering = true;
        log("first frame " + name(layer));
        if (layer == current && !opened) {
            open();
        } else if (layer == next && blending) {
            beginFade();
        }
    }

    /** The first frame of the first clip is on screen: lift the shade, then name the place. */
    private void open() {
        handler.removeCallbacks(openFallback);
        if (opened || current == null) return;
        opened = true;
        shade.animate().cancel();
        shade.animate().alpha(0f).setDuration(OPEN_FADE_MS).withLayer();
        scheduleCaption(current);
    }

    private void prepareNext() {
        if (single || next != null || current == null || order == null) return;
        next = current == lower ? upper : lower;
        if (next == upper) {   // its surface comes back at alpha 0: the first frame stays hidden until the dissolve
            setUpperAlpha(0f);
            upper.view.setVisibility(View.VISIBLE);
        }
        load(next, current.index + step);
    }

    /** The next clip starts while the current one plays out; the upper layer's fade follows its first frame. */
    private void startBlend(long ms) {
        if (blending || current == null) return;
        blendMs = ms;
        if (single) {   // one layer: cut to the next clip when this one is done (or now, after a key)
            if (ms == BLEND_MS) return;
            cutTo(current.index + step);
            return;
        }
        if (next == null) prepareNext();
        if (next == null || !next.prepared) {
            blendWanted = true;
            return;
        }
        blendWanted = false;
        blending = true;
        handler.removeCallbacks(prepareTask);
        handler.removeCallbacks(blendTask);
        hideCaption(Math.min(ms, CAPTION_FADE_MS));
        log("blend start " + name(next) + " " + next.clip.getName() + " " + ms + "ms");
        next.player.start();
        next.started = true;
        if (next.rendering) beginFade();
        else handler.postDelayed(fadeFallback, REVEAL_FALLBACK_MS);
    }

    private void beginFade() {
        handler.removeCallbacks(fadeFallback);
        if (!blending || next == null) return;
        final Layer incoming = next;
        float to = incoming == upper ? 1f : 0f;
        log("fade upper to " + to + " over " + blendMs + "ms");
        fadeUpper(to, blendMs, () -> finishBlend(incoming));
        scheduleCaption(incoming);
    }

    /** Fades the upper surface to the given alpha, one step per display frame, eased in and out. */
    private void fadeUpper(float to, long ms, Runnable end) {
        cancelFade();
        final float from = upperAlpha;
        fadeFrame = new Choreographer.FrameCallback() {
            private long start;

            @Override
            public void doFrame(long now) {
                if (fadeFrame != this) return;
                if (start == 0) start = now;
                float p = Math.min(1f, (now - start) / (ms * 1_000_000f));
                float eased = (float) (0.5 - 0.5 * Math.cos(Math.PI * p));
                setUpperAlpha(from + (to - from) * eased);
                if (p < 1f) {
                    Choreographer.getInstance().postFrameCallback(this);
                } else {
                    fadeFrame = null;
                    end.run();
                }
            }
        };
        Choreographer.getInstance().postFrameCallback(fadeFrame);
    }

    private void cancelFade() {
        if (fadeFrame == null) return;
        Choreographer.getInstance().removeFrameCallback(fadeFrame);
        fadeFrame = null;
    }

    private void setUpperAlpha(float alpha) {
        upperAlpha = alpha;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && upper != null) applyUpperAlpha(alpha);
    }

    @TargetApi(Build.VERSION_CODES.Q)
    private void applyUpperAlpha(float alpha) {
        SurfaceControl sc = upper.view.getSurfaceControl();
        if (sc == null || !sc.isValid()) return;
        if (upperTx == null) upperTx = new SurfaceControl.Transaction();
        ((SurfaceControl.Transaction) upperTx).setAlpha(sc, alpha).apply();
    }

    private void finishBlend(Layer incoming) {
        if (!blending || next != incoming) return;
        Layer outgoing = current;
        current = incoming;
        log("now " + name(current) + " " + current.clip.getName());
        next = null;
        blending = false;
        step = 1;
        setUpperAlpha(current == upper ? 1f : 0f);   // exact end values, whatever the last frame step was
        retire(outgoing);
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString(LAST, current.clip.getName()).apply();
        planAhead(current);
    }

    /** Releases the layer handed over from once it is off the screen, unless it has been given a new clip since.
     *  The emptied upper surface is destroyed too: kept, even at alpha 0, it holds the decoder's memory. */
    private void retire(Layer layer) {
        final int t = layer.token;
        handler.postDelayed(() -> {
            if (layer.token != t || layer == current || layer == next) return;
            log("release " + name(layer));
            layer.release();
            if (layer == upper) upper.view.setVisibility(View.INVISIBLE);
        }, RETIRE_MS);
    }

    private void completed(Layer layer, int t) {
        if (!layer.live(t) || layer != current) return;
        if (single) {
            cutTo(current.index + step);
        } else if (!blending) {
            startBlend(BLEND_MS);   // still waiting on the next clip; this one holds its last frame meanwhile
        }
    }

    /** One layer only: load the next clip in place. */
    private void cutTo(int i) {
        handler.removeCallbacks(prepareTask);
        handler.removeCallbacks(blendTask);
        hideCaption(SKIP_BLEND_MS);
        step = 1;
        load(current, i);
    }

    private void failed(Layer layer, int t) {
        if (t != layer.token) return;
        if (layer == next) {   // most likely the second decoder was refused: carry on with one layer
            log("next layer failed: one layer from now on");
            single = true;
            boolean wanted = blendWanted || blending;
            dropNext();
            if (wanted && current != null) cutTo(current.index + step);
            return;
        }
        if (layer != current) return;
        failures++;
        if (failures >= order.size()) {   // nothing here plays: the clock instead of a black screen
            startActivity(new Intent(this, ClockActivity.class));
            finish();
            return;
        }
        int i = layer.index >= 0 ? layer.index + 1 : 1;
        handler.post(() -> {
            if (current == layer) load(layer, i);
        });
    }

    private String name(Layer layer) {
        return layer == upper ? "upper" : "lower";
    }

    private static void log(String msg) {
        Log.i(TAG, msg);
    }

    private void dropNext() {
        handler.removeCallbacks(fadeFallback);
        blendWanted = false;
        blending = false;
        if (next == null) return;
        Layer dropped = next;
        next = null;
        dropped.release();
        cancelFade();
        setUpperAlpha(current == upper ? 1f : 0f);
        if (dropped == upper && current != upper) upper.view.setVisibility(View.INVISIBLE);
    }

    private void scheduleCaption(Layer layer) {
        if (captionTask != null) handler.removeCallbacks(captionTask);
        final File clip = layer.clip;
        final int t = layer.token;
        captionTask = () -> {
            if (layer.token == t && clip != null) showCaption(clip);
        };
        handler.postDelayed(captionTask, CAPTION_DELAY_MS);
    }

    private void showCaption(File clip) {
        String name = names.get(clip.getName());
        caption.animate().cancel();
        caption.setAlpha(0f);
        if (name == null || name.isEmpty()) return;
        int bar = name.indexOf('|');
        place.setText((bar >= 0 ? name.substring(0, bar) : name).trim());
        String more = bar >= 0 ? name.substring(bar + 1).trim() : "";
        detail.setText(more);
        detail.setVisibility(more.isEmpty() ? View.GONE : View.VISIBLE);
        caption.animate().alpha(1f).setStartDelay(0).setDuration(CAPTION_FADE_MS).withLayer();
        // The hold is timed here, not as an animator start delay, which the system animator scale shortens.
        handler.removeCallbacks(captionOut);
        handler.postDelayed(captionOut, CAPTION_FADE_MS + CAPTION_HOLD_MS);
    }

    private void hideCaption(long ms) {
        if (captionTask != null) handler.removeCallbacks(captionTask);
        handler.removeCallbacks(captionOut);
        caption.animate().cancel();
        caption.animate().alpha(0f).setStartDelay(0).setDuration(ms).withLayer();
    }

    private void releaseAll() {
        handler.removeCallbacksAndMessages(null);
        cancelFade();
        blending = blendWanted = false;
        if (upper != null) upper.release();
        if (lower != null) lower.release();
        current = next = null;
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        // The key that wakes the screensaver should not also act on Home, so every key is consumed here.
        if (event.getAction() != KeyEvent.ACTION_UP) return true;
        int code = event.getKeyCode();
        if (code == KeyEvent.KEYCODE_DPAD_RIGHT || code == KeyEvent.KEYCODE_DPAD_LEFT) {
            skip(code == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : -1);
        } else {
            finish();
        }
        return true;
    }

    private void skip(int dir) {
        if (current == null || current.player == null || blending) return;
        step = dir;
        if (!single && next != null && next.index != wrap(current.index + dir)) {
            next.release();   // prepared for the other direction: load the right clip on the same layer
            load(next, current.index + dir);
        }
        startBlend(SKIP_BLEND_MS);
    }

    @Override
    public boolean dispatchGenericMotionEvent(MotionEvent event) {
        finish();
        return true;
    }

    @Override
    @SuppressWarnings("deprecation")
    public void finish() {
        super.finish();
        overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out);
    }
}

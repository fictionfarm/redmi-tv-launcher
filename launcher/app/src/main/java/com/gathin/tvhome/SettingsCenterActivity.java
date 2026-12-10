package com.gathin.tvhome;

import android.app.Activity;
import android.app.ActivityManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.media.tv.TvInputInfo;
import android.media.tv.TvInputManager;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.StatFs;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.StaticLayout;
import android.text.TextUtils;
import android.text.format.DateUtils;
import android.text.format.Formatter;
import android.view.Display;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.net.Inet4Address;
import java.text.Collator;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingDeque;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * The launcher's Settings, laid out like a TV settings app: a picture or a large symbol with a short explanation
 * on the left, rounded rows on the right that turn white and lift when focused, and a page for each category.
 * Appearance, Apps, Inputs and Screen Saver are the launcher's own; Video and Audio, Network and Remotes open the
 * TV's own pages for them. It writes the same launcher_settings keys as LauncherSettingsActivity, so Home picks
 * every change up through the settings revision, as it does for that page.
 */
public final class SettingsCenterActivity extends Activity {
    @Override
    protected void attachBaseContext(Context base) {
        super.attachBaseContext(LauncherLocale.wrap(base));
    }

    /** The page to open on, PAGE_APPEARANCE for Home's palette button; the top level when absent. */
    static final String EXTRA_PAGE = "com.gathin.tvhome.extra.SETTINGS_PAGE";
    static final String PAGE_APPEARANCE = "appearance";
    /** In the result: the input Home should switch to (Inputs > a port > Switch to This Input). */
    static final String EXTRA_OPEN_INPUT = "com.gathin.tvhome.extra.OPEN_INPUT";

    private static final String ROOT = "root";
    private static final int ADVANCED_REQUEST = 1;

    private static final String[] COLUMNS = {"4", "5", "6", "7"};
    private static final String[] ROWS = {"0", "1", "2", "3"};
    private static final String[] DOCK = {"100", "70", "50", "30"};
    private static final String[] CLOCKS = {"system", "12", "24"};
    private static final int[] IDLE_MINUTES = {0, 5, 10, 15, 30};
    /** Names offered for an input, after its default; product names stay as they are in every language. */
    private static final String[] INPUT_PRODUCTS = {"PlayStation 5", "Xbox", "Nintendo Switch", "Apple TV"};
    private static final int[] INPUT_KINDS = {R.string.center_input_name_console, R.string.center_input_name_box,
            R.string.center_input_name_pc, R.string.center_input_name_soundbar};
    /** Wallpaper card keys besides file names: the theme's own behaviour, and no picture. */
    private static final String AUTO = "\u0000auto", NONE = "none";
    /** The Wallpaper page's last card, and the pages it and Screen Saver > Videos open (MediaImports). */
    private static final String ADD = "\u0000add";
    static final String PAGE_IMPORT_PHOTOS = "import:photos", PAGE_IMPORT_VIDEOS = "import:videos";
    private static final int MEDIA_REQUEST = 2;
    private static final int IMPORT_COLUMNS = 3;

    private static final int ROW_BG = 0x1FFFFFFF, ROW_BG_FOCUSED = 0xFFFFFFFF;
    private static final int TEXT = 0xFFFFFFFF, TEXT_FOCUSED = 0xFF16161A;
    private static final int VALUE = 0x99FFFFFF, VALUE_FOCUSED = 0xFF63636B;

    private SharedPreferences choices;
    private Config config;
    private float density;
    private boolean motion;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService decoder = Executors.newSingleThreadExecutor();
    private final Map<String, Bitmap> thumbs = new HashMap<>();

    private ImageView backdrop, preview, glyph;
    private View previewCard, glyphCard;
    private LinearLayout leftPane, previewDock, list;
    private TextView pageTitle, descTitle, descBody;
    private ScrollView scroll;
    private File previewFile, backdropFile;
    private int glyphRes;

    /** The page on screen, and under it the pages Back returns to, each with the row to focus there. */
    private String page = ROOT;
    private final ArrayDeque<String[]> stack = new ArrayDeque<>();
    private String focusedKey;
    /** Moves on every page change, so a list that loads in the background lands only on its own page. */
    private int pageToken;
    private final Map<String, View> views = new LinkedHashMap<>();

    private List<File> images = new ArrayList<>();
    private Map<String, String> captions = new HashMap<>();
    /** Whether the top level offers Inputs; asked once, as the board's ports do not change while this is open. */
    private Boolean hasInputs;

    /** wallpapers/ names that are copies of photos from the TV's storage, with their originals' names. */
    private Map<String, String> imported = new HashMap<>();
    private Map<String, String> videoCaptions = new HashMap<>();
    private boolean mediaAsked, mediaDenied;
    private final Map<String, MediaCard> mediaCards = new HashMap<>();
    private final Map<String, Bitmap> mediaThumbs = new HashMap<>();
    /** Moves on every page change; read on the decoder thread, so a page left behind stops loading thumbnails. */
    private volatile int mediaToken;
    private volatile String previewKey;
    private final ExecutorService previewer = Executors.newSingleThreadExecutor();
    /** The photo pages' thumbnails, apart from the decoder. */
    private final ExecutorService thumbnailer = Executors.newSingleThreadExecutor();
    /**
     * Video frames, one at a time for the whole launcher: the TV decodes them in software, slowly and with a lot of
     * memory. The focused video's goes to the front of the line.
     */
    private static final ThreadPoolExecutor FRAMES =
            new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, new LinkedBlockingDeque<>());
    /** This page's frames still in line, by key: to move one forward, or to take them out when the page goes. */
    private final Map<String, Runnable> waitingFrames = new ConcurrentHashMap<>();
    /** A copy whose original is gone is the only one left: it takes a second OK, within a few seconds, to remove. */
    private String armedKey;
    private long armedAt;

    /** One card on an import page, kept to update its check and its line while a copy runs. */
    private static final class MediaCard {
        MediaImports.Item item;
        ImageView image, badge, placeholder;
        TextView sub;
        String title, line;
    }

    private final MediaImports.Listener mediaListener = new MediaImports.Listener() {
        @Override
        public void progress(String key, int percent) {
            MediaCard mc = mediaCards.get(key);
            if (mc != null) mc.sub.setText(busyText(percent));
        }

        @Override
        public void done(String key, int result, File copy) {
            if (isDestroyed()) return;
            boolean video = MediaImports.video(key);
            MediaCard mc = mediaCards.get(key);
            if (mc != null) {
                if (copy != null) mc.item.copy = copy;
                mc.sub.setText(mc.line);
                mc.badge.setVisibility(mc.item.copy != null ? View.VISIBLE : View.GONE);
                if (key.equals(focusedKey)) describe(mc.title, mediaDesc(mc.item));
            }
            if (result != MediaImports.OK) {
                toast(result == MediaImports.NO_SPACE ? R.string.import_no_space : R.string.import_failed);
                return;
            }
            toast(video ? R.string.import_added_video : R.string.import_added_photo);
            mediaChanged(video);
        }
    };

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        UiFont.install(this);
        setContentView(R.layout.activity_settings_center);
        density = getResources().getDisplayMetrics().density;
        choices = getSharedPreferences(Config.SETTINGS_NAME, MODE_PRIVATE);
        config = Config.load(this);
        motion = config.animations && !config.reducedMotion;
        backdrop = findViewById(R.id.backdrop);
        preview = findViewById(R.id.preview);
        previewDock = findViewById(R.id.previewDock);
        previewCard = findViewById(R.id.previewCard);
        glyphCard = findViewById(R.id.glyphCard);
        glyph = findViewById(R.id.glyph);
        leftPane = findViewById(R.id.leftPane);
        list = findViewById(R.id.list);
        pageTitle = findViewById(R.id.pageTitle);
        descTitle = findViewById(R.id.descTitle);
        descBody = findViewById(R.id.descBody);
        scroll = findViewById(R.id.scroll);
        leftPane.getViewTreeObserver().addOnGlobalLayoutListener(this::fitDescription);

        // photo_home: the picture behind is blurred (setBackdrop), so a lighter shade keeps the text readable on it.
        findViewById(R.id.scrim).setBackground(new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                config.photoHome ? new int[]{0xB3000000, 0x8C000000, 0xA6000000}
                        : new int[]{0xCC000000, 0xB8000000, 0xD9000000}));
        previewCard.setBackground(solid(0xFF1C1F26, 18));
        rounded(previewCard, 18);
        glyphCard.setBackground(solid(0x14FFFFFF, 18));   // its symbol sits well inside: no outline clip needed
        leftPane.post(() -> {   // both cards 16:9 at whatever width the left pane gets, shown or not
            int width = leftPane.getWidth() - leftPane.getPaddingLeft() - leftPane.getPaddingRight();
            int height = Math.round(width * 9f / 16f);
            for (View card : new View[]{previewCard, glyphCard}) {
                ViewGroup.LayoutParams lp = card.getLayoutParams();
                lp.height = height;
                card.setLayoutParams(lp);
            }
        });

        loadImages();
        MediaImports.listener = mediaListener;

        setBackdrop(displayedWallpaper());
        String start = getIntent().getStringExtra(EXTRA_PAGE);
        show(start != null ? start : ROOT, null, 0);
    }

    @Override
    protected void onRestart() {
        super.onRestart();
        // Back from the TV's own Network or About page, or the clock preview: values there may have changed.
        // An import page looks again: a USB drive may be in now, or the launcher's App info allowed the media.
        if (ROOT.equals(page) || "about".equals(page) || page.startsWith("import:")) show(page, focusedKey, 0);
    }

    @Override
    protected void onResume() {
        super.onResume();
        MediaImports.listener = mediaListener;
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != MEDIA_REQUEST) return;
        mediaDenied = !MediaImports.allowed(this);
        if (page.startsWith("import:")) show(page, focusedKey, 0);
    }

    @Override
    protected void onStop() {
        super.onStop();
        dropFrames();   // a hidden page takes no more frames: the screensaver may need the decoder; back, it asks again
    }

    @Override
    protected void onDestroy() {
        dropFrames();
        decoder.shutdownNow();
        previewer.shutdownNow();
        thumbnailer.shutdownNow();
        if (MediaImports.listener == mediaListener) MediaImports.listener = null;
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        back();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != ADVANCED_REQUEST || resultCode != RESULT_OK) return;
        // Its Reorder row hands over to Home, like ours; anything else it saved already moved the revision.
        if (data != null && data.getBooleanExtra(LauncherSettingsActivity.EXTRA_REORDER, false)) {
            setResult(RESULT_OK, data);
            finish();
            return;
        }
        setResult(RESULT_OK);
        config = Config.load(this);
        motion = config.animations && !config.reducedMotion;
    }

    // ---- navigation ----

    private void go(String next, String fromKey) {
        stack.push(new String[]{page, fromKey});
        show(next, null, 1);
    }

    private void back() {
        String[] previous = stack.poll();
        if (previous == null) {
            finish();
            return;
        }
        show(previous[0], previous[1], -1);
    }

    /** direction: 1 deeper, -1 back, 0 the same page again. */
    private void show(String next, String focusKey, int direction) {
        page = next;
        pageToken++;
        swap(direction, () -> build(next, focusKey));
    }

    private void build(String p, String focusKey) {
        boolean importing = p.startsWith("import:");
        boolean look = PAGE_APPEARANCE.equals(p) || "wallpaper".equals(p) || importing
                || (p.startsWith("choice:") && !"choice:idle".equals(p) && !"choice:kind".equals(p));
        previewCard.setVisibility(look ? View.VISIBLE : View.GONE);
        glyphCard.setVisibility(look ? View.GONE : View.VISIBLE);
        previewDock.setVisibility(PAGE_IMPORT_VIDEOS.equals(p) ? View.GONE : View.VISIBLE);   // no Home on a video
        mediaCards.clear();
        mediaToken++;
        previewKey = null;
        dropFrames();
        preview.setScaleType(ImageView.ScaleType.CENTER_CROP);
        if (!importing) mediaThumbs.clear();
        if (PAGE_APPEARANCE.equals(p)) buildAppearance(focusKey);
        else if ("wallpaper".equals(p)) buildWallpapers(focusKey);
        else if (p.startsWith("choice:")) buildChoice(p.substring("choice:".length()));
        else if ("apps".equals(p)) buildApps(focusKey);
        else if ("apps_home".equals(p)) buildAppsHome();
        else if ("inputs".equals(p)) buildInputs(focusKey);
        else if (p.startsWith("input:")) buildInput(p.substring("input:".length()), focusKey);
        else if (p.startsWith("input_name:")) buildInputName(p.substring("input_name:".length()));
        else if ("screensaver".equals(p)) buildScreensaver(focusKey);
        else if ("system".equals(p)) buildSystem(focusKey);
        else if ("about".equals(p)) buildAbout(focusKey);
        else if (importing) buildImport(PAGE_IMPORT_VIDEOS.equals(p), focusKey);
        else buildRoot(focusKey);
    }

    /** Focuses the row with this key, else the fallback, else the first row, scrolled to the top. */
    private void focus(String key, String fallback) {
        View v = key == null ? null : views.get(key);
        if (v == null) {
            scroll.scrollTo(0, 0);
            v = fallback == null ? null : views.get(fallback);
        }
        if (v == null && !views.isEmpty()) v = views.values().iterator().next();
        if (v != null) v.requestFocus();
    }

    // ---- pages ----

    private void buildRoot(String focusKey) {
        pageTitle.setText(R.string.center_title);
        entry("appearance", R.drawable.ic_appearance, R.string.center_appearance,
                images.isEmpty() ? "" : wallpaperLabel(choice()), R.string.center_desc_appearance,
                () -> go(PAGE_APPEARANCE, "appearance"));
        entry("apps", R.drawable.ic_apps, R.string.center_apps, "", R.string.center_desc_apps,
                () -> go("apps", "apps"));
        if (hasInputs == null) hasInputs = !ports().isEmpty();
        if (hasInputs) {
            entry("inputs", R.drawable.ic_input, R.string.center_inputs, "", R.string.center_desc_inputs,
                    () -> go("inputs", "inputs"));
        }
        entry("screensaver", R.drawable.ic_screensaver, R.string.center_screensaver,
                idleLabel(config.homeIdleClockMinutes), R.string.center_desc_screensaver,
                () -> go("screensaver", "screensaver"));
        gap();
        entry("av", R.drawable.ic_picture, R.string.center_av, "", R.string.center_desc_av,
                () -> open(SystemSettings.intent(this, Settings.ACTION_SOUND_SETTINGS)));
        int net = network();
        entry("network", net == 2 ? R.drawable.ic_ethernet : R.drawable.ic_wifi, R.string.center_network,
                s(net == 2 ? R.string.center_network_ethernet : net == 1 ? R.string.center_network_wifi
                        : R.string.center_network_none),
                R.string.center_desc_network, () -> open(SystemSettings.intent(this, Settings.ACTION_WIFI_SETTINGS)));
        entry("remotes", R.drawable.ic_remote, R.string.center_remotes, "", R.string.center_desc_remotes,
                () -> open(SystemSettings.intent(this, Settings.ACTION_BLUETOOTH_SETTINGS)));
        entry("system", R.drawable.ic_system, R.string.center_system, "", R.string.center_desc_system,
                () -> go("system", "system"));
        focus(focusKey, "appearance");
    }

    private void buildAppearance(String focusKey) {
        pageTitle.setText(R.string.appearance_title);
        section(R.string.appearance_section_wallpaper, true);
        if (!images.isEmpty()) {
            row("wallpaper", s(R.string.appearance_wallpaper), wallpaperLabel(choice()), true,
                    s(R.string.appearance_desc_wallpaper), () -> go("wallpaper", "wallpaper"), null);
        }
        row("add_photos", s(R.string.import_add_photos), "", true, s(R.string.import_desc_photos),
                () -> go(PAGE_IMPORT_PHOTOS, "add_photos"), null);
        section(R.string.appearance_section_home, false);
        row("columns", s(R.string.appearance_columns), String.valueOf(config.columns), true,
                s(R.string.appearance_desc_columns), () -> go("choice:columns", "columns"), null);
        row("rows", s(R.string.appearance_rows), String.valueOf(config.rowsBelowDock), true,
                s(R.string.appearance_desc_rows), () -> go("choice:rows", "rows"), null);
        row("dock", s(R.string.appearance_dock), config.dockOpacity + "%", true,
                s(R.string.appearance_desc_dock), () -> go("choice:dock", "dock"), null);
        section(R.string.appearance_section_display, false);
        row("clock", s(R.string.appearance_clock), clockLabel(config.clockFormat), true,
                s(R.string.appearance_desc_clock), () -> go("choice:clock", "clock"), null);
        row("animations", s(R.string.appearance_animations), onOff(config.animations), false,
                s(R.string.appearance_desc_animations), this::toggleAnimations, null);
        View advanced = row("advanced", s(R.string.appearance_advanced),
                onOff(config.animations && config.advancedEffects), false,
                s(R.string.appearance_desc_advanced), this::toggleAdvanced, null);
        if (!config.animations) advanced.setAlpha(0.45f);
        section(R.string.appearance_section_more, false);
        row("reset", s(R.string.appearance_reset), hasOnTvChoices() ? "" : s(R.string.appearance_reset_done), false,
                s(R.string.appearance_desc_reset), this::reset, null);

        setPreview(displayedWallpaper());
        mock(config.columns, config.dockOpacity);
        focus(focusKey, images.isEmpty() ? "add_photos" : "wallpaper");
    }

    private void buildChoice(String key) {
        List<String> values = new ArrayList<>();
        String current, title, desc;
        switch (key) {
            case "columns":
                values.addAll(Arrays.asList(COLUMNS)); current = String.valueOf(config.columns);
                title = s(R.string.appearance_columns); desc = s(R.string.appearance_desc_columns);
                break;
            case "rows":
                values.addAll(Arrays.asList(ROWS)); current = String.valueOf(config.rowsBelowDock);
                title = s(R.string.appearance_rows); desc = s(R.string.appearance_desc_rows);
                break;
            case "dock":
                values.addAll(Arrays.asList(DOCK)); current = String.valueOf(config.dockOpacity);
                title = s(R.string.appearance_dock); desc = s(R.string.appearance_desc_dock);
                break;
            case "idle":
                for (int m : IDLE_MINUTES) values.add(String.valueOf(m));
                current = String.valueOf(config.homeIdleClockMinutes);
                if (!values.contains(current)) {   // a theme's own value, such as 20, stays offered
                    values.add(current);
                    Collections.sort(values, (a, b) -> Integer.compare(Integer.parseInt(a), Integer.parseInt(b)));
                }
                title = s(R.string.center_idle_start); desc = s(R.string.center_desc_idle);
                glyph(R.drawable.ic_screensaver);
                break;
            case "kind":
                values.add(Aerials.AERIAL); values.add(Aerials.CLOCK); current = Aerials.kind(this);
                title = s(R.string.center_saver_kind); desc = kindDesc();
                glyph(R.drawable.ic_screensaver);
                break;
            default:
                values.addAll(Arrays.asList(CLOCKS)); current = config.clockFormat;
                title = s(R.string.appearance_clock); desc = s(R.string.appearance_desc_clock);
                break;
        }
        pageTitle.setText(title);
        View focus = null;
        for (String value : values) {
            String label = "dock".equals(key) ? value + "%" : "clock".equals(key) ? clockLabel(value)
                    : "idle".equals(key) ? idleLabel(Integer.parseInt(value))
                    : "kind".equals(key) ? kindLabel(value) : value;
            Runnable onFocus = null;
            if ("columns".equals(key)) onFocus = () -> mock(Integer.parseInt(value), config.dockOpacity);
            else if ("dock".equals(key)) onFocus = () -> mock(config.columns, Integer.parseInt(value));
            String note = "kind".equals(key) && Aerials.AERIAL.equals(value) ? aerialCount() : null;
            View r = row(key + ":" + value, label, note, false, desc, () -> {
                apply(key, value);
                back();
            }, onFocus);
            if (value.equals(current)) {
                check(r, true);
                focus = r;
            }
        }
        if (focus != null) focus.requestFocus();
        else focus(null, null);
    }

    private void buildWallpapers(String focusKey) {
        list.removeAllViews();
        views.clear();
        pageTitle.setText(R.string.appearance_wallpaper);
        String choice = choice();
        List<String> keys = new ArrayList<>();
        keys.add(AUTO);
        for (File f : images) keys.add(f.getName());
        keys.add(NONE);
        keys.add(ADD);
        LinearLayout line = null;
        View focus = null;
        for (int i = 0; i < keys.size(); i++) {
            if (i % 2 == 0) {
                line = new LinearLayout(this);
                line.setOrientation(LinearLayout.HORIZONTAL);
                line.setClipChildren(false);
                line.setClipToPadding(false);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                lp.topMargin = dp(i == 0 ? 8 : 28);
                list.addView(line, lp);
            }
            String key = keys.get(i);
            boolean selected = AUTO.equals(key) ? choice == null : key.equals(choice);
            View card = wallpaperCard(key, selected);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i % 2 == 1) lp.setMarginStart(dp(28));
            line.addView(card, lp);
            if (key.equals(focusKey) || (focusKey == null && selected)) focus = card;
        }
        if (keys.size() % 2 == 1) {   // keep the last card at half width
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, 1, 1f);
            lp.setMarginStart(dp(28));
            line.addView(new View(this), lp);
        }
        if (focusKey == null) scroll.scrollTo(0, 0);
        (focus != null ? focus : views.get(AUTO)).requestFocus();
    }

    private void buildApps(String focusKey) {
        pageTitle.setText(R.string.center_apps);
        glyph(R.drawable.ic_apps);
        row("apps_home", s(R.string.center_apps_home), "", true, s(R.string.center_desc_apps_home),
                () -> go("apps_home", "apps_home"), null);
        row("reorder", s(R.string.appearance_reorder), "", true, s(R.string.appearance_desc_reorder),
                this::reorder, null);
        focus(focusKey, "apps_home");
    }

    private static final class AppEntry {
        String pkg, label;
        Drawable icon;
        boolean onHome;
    }

    /** Every app Home could show, ticked where it does; read off the main thread as the app library does. */
    private void buildAppsHome() {
        pageTitle.setText(R.string.center_apps_home);
        glyph(R.drawable.ic_apps);
        describe(s(R.string.center_apps_home), s(R.string.center_desc_apps_home));
        TextView loading = text(s(R.string.center_loading), 20, VALUE, false);
        loading.setPaddingRelative(dp(8), dp(24), 0, 0);
        list.addView(loading);

        int token = pageToken;
        PackageManager pm = getPackageManager();
        String self = getPackageName();
        Set<String> excluded = new HashSet<>(config.libraryExcludedApps);
        excluded.addAll(config.topBarApps);   // those live in the top bar, not on the grid
        Set<String> hidden = new HashSet<>(config.hiddenApps);
        Set<String> preload = new HashSet<>(config.libraryApps);
        Locale locale = getResources().getConfiguration().getLocales().get(0);
        try {
            decoder.execute(() -> {
                Set<String> added = new HashSet<>(LibraryApps.load(this));
                added.addAll(preload);
                Set<String> removed = LibraryApps.loadRemoved(this);
                Map<String, ResolveInfo> unique = new LinkedHashMap<>();
                Set<String> tv = new HashSet<>();
                for (String category : new String[]{Intent.CATEGORY_LEANBACK_LAUNCHER, Intent.CATEGORY_LAUNCHER}) {
                    for (ResolveInfo info : pm.queryIntentActivities(new Intent(Intent.ACTION_MAIN).addCategory(category), 0)) {
                        if (info.activityInfo == null || !info.activityInfo.exported) continue;
                        String pkg = info.activityInfo.packageName;
                        if (Intent.CATEGORY_LEANBACK_LAUNCHER.equals(category)) tv.add(pkg);
                        if (!pkg.equals(self) && !excluded.contains(pkg) && !unique.containsKey(pkg)) unique.put(pkg, info);
                    }
                }
                List<AppEntry> apps = new ArrayList<>();
                for (Map.Entry<String, ResolveInfo> e : unique.entrySet()) {
                    AppEntry a = new AppEntry();
                    a.pkg = e.getKey();
                    a.label = Cards.cleanLabel(String.valueOf(e.getValue().loadLabel(pm)), a.pkg);
                    try {
                        a.icon = e.getValue().loadIcon(pm);
                    } catch (RuntimeException ignored) {
                        a.icon = null;
                    }
                    a.onHome = LibraryApps.visible(tv.contains(a.pkg), hidden.contains(a.pkg),
                            added.contains(a.pkg), removed.contains(a.pkg));
                    apps.add(a);
                }
                Collator collator = Collator.getInstance(locale);
                Collections.sort(apps, (x, y) -> collator.compare(x.label, y.label));
                main.post(() -> {
                    if (isDestroyed() || token != pageToken) return;
                    list.removeView(loading);
                    for (AppEntry a : apps) appRow(a);
                    focus(null, null);
                });
            });
        } catch (RuntimeException ignored) {
            // the page is closing
        }
    }

    private void appRow(AppEntry a) {
        View r = row("app:" + a.pkg, a.label, null, false, s(R.string.center_desc_app_toggle), null,
                () -> glyph(a.icon));
        ImageView icon = new ImageView(this);
        icon.setImageDrawable(a.icon);
        icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(dp(40), dp(40));
        ip.setMarginEnd(dp(18));
        ((LinearLayout) r).addView(icon, 0, ip);
        check(r, a.onHome);
        r.setOnClickListener(x -> {
            boolean next = !a.onHome;
            if (!LibraryApps.save(this, a.pkg, next)) {
                Toast.makeText(this, R.string.library_save_failed, Toast.LENGTH_LONG).show();
                return;
            }
            a.onHome = next;
            check(r, next);
            changed();
        });
    }

    /** A port as Inputs lists it: the device on it takes its row, as in Home's Inputs menu. */
    static final class Port {
        String id, label, systemName, switchId;
        boolean hdmi;
        int state = -1;
    }

    private void buildInputs(String focusKey) {
        pageTitle.setText(R.string.center_inputs);
        glyph(R.drawable.ic_input);
        for (Port p : ports()) {
            String own = InputPrefs.label(this, p.id);
            String name = own != null ? own : p.systemName;
            String label = name == null ? p.label : name + " · " + p.label;
            String value = InputPrefs.hidden(this, p.id) ? s(R.string.center_input_hidden) : stateLabel(p.state);
            int icon = p.hdmi ? R.drawable.ic_input : R.drawable.ic_av;
            row("input:" + p.id, label, value, true, s(R.string.center_desc_inputs),
                    () -> go("input:" + p.id, "input:" + p.id), () -> glyph(icon));
        }
        focus(focusKey, null);
    }

    private void buildInput(String id, String focusKey) {
        Port p = port(id);
        if (p == null) {   // unplugged board input or a firmware change: nothing to show here any more
            main.post(this::back);
            return;
        }
        String own = InputPrefs.label(this, p.id);
        String name = own != null ? own : p.systemName != null ? p.systemName : p.label;
        pageTitle.setText(name.equals(p.label) ? p.label : name + " · " + p.label);
        glyph(p.hdmi ? R.drawable.ic_input : R.drawable.ic_av);
        row("switch", s(R.string.center_input_switch), stateLabel(p.state), false,
                s(R.string.center_desc_input_switch), () -> {
                    setResult(RESULT_OK, new Intent().putExtra(EXTRA_OPEN_INPUT, p.switchId));
                    finish();
                }, null);
        row("name", s(R.string.center_input_name), name, true, s(R.string.center_desc_input_name),
                () -> go("input_name:" + p.id, "name"), null);
        boolean hidden = InputPrefs.hidden(this, p.id);
        row("show", s(R.string.center_input_show), onOff(!hidden), false, s(R.string.center_desc_input_show), () -> {
            InputPrefs.setHidden(this, p.id, !hidden);   // Home reads it each time its Inputs menu opens
            show(page, "show", 0);
        }, null);
        focus(focusKey, "switch");
    }

    private void buildInputName(String id) {
        Port p = port(id);
        if (p == null) {
            main.post(this::back);
            return;
        }
        pageTitle.setText(R.string.center_input_name);
        glyph(p.hdmi ? R.drawable.ic_input : R.drawable.ic_av);
        String own = InputPrefs.label(this, p.id);
        String desc = s(R.string.center_desc_input_name);
        String fallback = p.systemName != null ? p.systemName : p.label;
        View focus = row("default", getString(R.string.center_input_name_default, fallback), null, false, desc, () -> {
                    InputPrefs.setLabel(this, p.id, null);
                    back();
                }, null);
        check(focus, own == null);
        List<String> names = new ArrayList<>(Arrays.asList(INPUT_PRODUCTS));
        for (int kind : INPUT_KINDS) names.add(s(kind));
        if (own != null && !names.contains(own)) names.add(0, own);   // a name saved in another language
        if (own == null) names.remove(fallback);   // "Default (PlayStation 5)" already is that name
        for (String n : names) {
            View r = row("name:" + n, n, null, false, desc, () -> {
                InputPrefs.setLabel(this, p.id, n);
                back();
            }, null);
            if (n.equals(own)) {
                check(r, true);
                focus = r;
            }
        }
        focus.requestFocus();
    }

    private void buildScreensaver(String focusKey) {
        pageTitle.setText(R.string.center_screensaver);
        glyph(R.drawable.ic_screensaver);
        row("kind", s(R.string.center_saver_kind), kindLabel(Aerials.kind(this)), true, kindDesc(),
                () -> go("choice:kind", "kind"), null);
        row("videos", s(R.string.import_videos_title), videoCount(), true, s(R.string.import_desc_videos),
                () -> go(PAGE_IMPORT_VIDEOS, "videos"), null);
        row("idle", s(R.string.center_idle_start), idleLabel(config.homeIdleClockMinutes), true,
                s(R.string.center_desc_idle), () -> go("choice:idle", "idle"), null);
        row("preview", s(R.string.center_idle_preview), "", false, s(R.string.center_desc_idle_preview),
                () -> startActivity(Aerials.screensaver(this)), null);
        focus(focusKey, "kind");
    }

    private void buildSystem(String focusKey) {
        pageTitle.setText(R.string.center_system);
        glyph(R.drawable.ic_system);
        row("about", s(R.string.center_about), "", true, s(R.string.center_desc_about),
                () -> go("about", "about"), null);
        if (HomeKeyService.canOpenPowerMenu()) {
            row("power", s(R.string.power_menu), "", false, s(R.string.center_desc_power),
                    HomeKeyService::openPowerMenu, null);
        }
        Intent vendor = SystemSettings.vendorIntent(this);
        if (vendor != null) {
            boolean xiaomi = vendor.getComponent() != null
                    && vendor.getComponent().getPackageName().startsWith("com.xiaomi");
            row("vendor", s(xiaomi ? R.string.center_vendor_settings : R.string.native_settings), "", true,
                    s(R.string.center_desc_vendor_settings), () -> open(vendor), null);
        }
        Intent aosp = activity("com.android.tv.settings", "com.android.tv.settings.MainSettings");
        Intent android = aosp != null ? aosp : SystemSettings.intent(this, Settings.ACTION_SETTINGS);
        row("android", s(R.string.center_android_settings), "", true, s(R.string.center_desc_android_settings),
                () -> open(android), null);
        row("launcher", s(R.string.launcher_settings), "", true, s(R.string.center_desc_launcher_settings),
                () -> startActivityForResult(new Intent(this, LauncherSettingsActivity.class), ADVANCED_REQUEST), null);
        focus(focusKey, "about");
    }

    private void buildAbout(String focusKey) {
        pageTitle.setText(R.string.center_about);
        glyph(R.drawable.ic_system);
        info("model", R.string.center_about_model, Build.MODEL);
        info("android", R.string.center_about_android, "Android " + Build.VERSION.RELEASE);
        info("memory", R.string.center_about_memory, memory());
        info("storage", R.string.center_about_storage, storage());
        info("display", R.string.center_about_display, display());
        String ip = ip();
        if (ip != null) info("ip", R.string.center_about_ip, ip);
        info("launcher", R.string.center_about_launcher, version());
        Intent xiaomi = activity("com.xiaomi.mitv.settings", "com.xiaomi.mitv.settings.entry.AboutActivity");
        Intent more = xiaomi != null ? xiaomi : SystemSettings.intent(this, Settings.ACTION_DEVICE_INFO_SETTINGS);
        row("more", s(R.string.center_about_more), "", true, s(R.string.center_desc_about_more),
                () -> open(more), null);
        focus(focusKey, "model");
    }

    // ---- actions ----

    private void apply(String key, String value) {
        SharedPreferences.Editor e = choices.edit();
        switch (key) {
            case "columns": e.putInt("columns", Integer.parseInt(value)); break;
            case "rows": e.putInt(Config.ROWS_BELOW_DOCK_KEY, Integer.parseInt(value)); break;
            case "dock": e.putInt(Config.DOCK_OPACITY_KEY, Integer.parseInt(value)); break;
            case "idle": e.putInt(Config.IDLE_CLOCK_KEY, Integer.parseInt(value)); break;
            case "kind": e.putString(Config.SCREENSAVER_KEY, value); break;
            default: e.putString(Config.CLOCK_FORMAT_KEY, value); break;
        }
        e.apply();
        changed();
    }

    private void selectWallpaper(String key) {
        if (AUTO.equals(key)) choices.edit().remove(Config.WALLPAPER_CHOICE_KEY).apply();
        else choices.edit().putString(Config.WALLPAPER_CHOICE_KEY, key).apply();
        changed();
        setBackdrop(displayedWallpaper());
        buildWallpapers(key);
    }

    private void toggleAnimations() {
        boolean on = !config.animations;
        choices.edit().putBoolean("animations", on).putBoolean("advanced_effects", on && config.advancedEffects).apply();
        changed();
        motion = config.animations && !config.reducedMotion;
        show(page, "animations", 0);
    }

    private void toggleAdvanced() {
        if (!config.animations) return;
        choices.edit().putBoolean("advanced_effects", !config.advancedEffects).apply();
        changed();
        show(page, "advanced", 0);
    }

    private void reset() {
        if (!hasOnTvChoices()) return;
        choices.edit().remove("columns").remove(Config.ROWS_BELOW_DOCK_KEY).remove("animations")
                .remove("advanced_effects").remove(Config.WALLPAPER_CHOICE_KEY)
                .remove(Config.DOCK_OPACITY_KEY).remove(Config.CLOCK_FORMAT_KEY).remove(OpenOnStart.KEY).commit();
        changed();
        motion = config.animations && !config.reducedMotion;
        setBackdrop(displayedWallpaper());
        show(page, "reset", 0);
    }

    private void reorder() {
        setResult(RESULT_OK, new Intent().putExtra(LauncherSettingsActivity.EXTRA_REORDER, true));
        finish();
    }

    /** Saved: Home rebuilds on its next resume because the change count moved (see LauncherSettingsActivity). */
    private void changed() {
        setResult(RESULT_OK);
        choices.edit().putLong(Config.SETTINGS_REVISION_KEY,
                choices.getLong(Config.SETTINGS_REVISION_KEY, 0) + 1).apply();
        config = Config.load(this);
    }

    /** The Appearance page's own choices; Reset there clears these and nothing else. */
    private boolean hasOnTvChoices() {
        return choices.contains("columns") || choices.contains(Config.ROWS_BELOW_DOCK_KEY)
                || choices.contains("animations") || choices.contains("advanced_effects")
                || choices.contains(Config.WALLPAPER_CHOICE_KEY) || choices.contains(Config.DOCK_OPACITY_KEY)
                || choices.contains(Config.CLOCK_FORMAT_KEY) || choices.contains(OpenOnStart.KEY);
    }

    /** One of the TV's own pages; Back there returns here. */
    private void open(Intent intent) {
        try {
            startActivity(intent);
        } catch (RuntimeException e) {   // ActivityNotFoundException, SecurityException
            Toast.makeText(this, R.string.not_available, Toast.LENGTH_SHORT).show();
        }
    }

    /** An explicit intent for an installed activity, or null. */
    private Intent activity(String pkg, String cls) {
        ComponentName component = new ComponentName(pkg, cls);
        try {
            getPackageManager().getActivityInfo(component, 0);
            return new Intent().setComponent(component);
        } catch (PackageManager.NameNotFoundException e) {
            return null;
        }
    }

    // ---- inputs ----

    private Port port(String id) {
        for (Port p : ports()) if (p.id.equals(id)) return p;
        return null;
    }

    /** The passthrough ports Home's Inputs menu can list, HDMI first; read the same way as MainActivity.showInputs. */
    private List<Port> ports() {
        return ports(this, config);
    }

    /** The same list for another screen (SettingsHubActivity's Inputs). */
    static List<Port> ports(Context ctx, Config config) {
        List<Port> out = new ArrayList<>();
        TvInputManager tim = (TvInputManager) ctx.getSystemService(Context.TV_INPUT_SERVICE);
        if (tim == null) return out;
        List<TvInputInfo> inputs;
        try {
            inputs = new ArrayList<>(tim.getTvInputList());
        } catch (RuntimeException e) {
            return out;
        }
        // Each label is a call into the package manager: read them once, not on every comparison.
        Map<String, String> labels = new HashMap<>();
        for (TvInputInfo info : inputs) labels.put(info.getId(), String.valueOf(info.loadLabel(ctx)));
        Collections.sort(inputs, (a, b) -> {
            boolean ha = a.getType() == TvInputInfo.TYPE_HDMI, hb = b.getType() == TvInputInfo.TYPE_HDMI;
            if (ha != hb) return ha ? -1 : 1;
            return labels.get(a.getId()).compareToIgnoreCase(labels.get(b.getId()));
        });
        Set<String> ids = new HashSet<>();
        for (TvInputInfo info : inputs) ids.add(info.getId());
        Map<String, TvInputInfo> device = new HashMap<>();   // the first CEC device on each port
        for (TvInputInfo info : inputs) {
            String parent = info.getParentId();
            if (parent == null || !ids.contains(parent) || device.containsKey(parent)) continue;
            if (!info.isPassthroughInput() || info.isHidden(ctx)) continue;
            device.put(parent, info);
        }
        // Some TVs report every HDMI port as connected whether or not anything is plugged in (see showInputs).
        int hdmiPorts = 0, hdmiConnected = 0;
        for (TvInputInfo info : inputs) {
            if (!info.isPassthroughInput() || info.getType() != TvInputInfo.TYPE_HDMI) continue;
            if (info.getParentId() != null && ids.contains(info.getParentId())) continue;
            hdmiPorts++;
            if (state(tim, info.getId()) == TvInputManager.INPUT_STATE_CONNECTED) hdmiConnected++;
        }
        boolean bogus = config.inputsCecStateOnly || (hdmiPorts > 1 && hdmiConnected == hdmiPorts);
        for (TvInputInfo info : inputs) {
            if (!info.isPassthroughInput() || info.isHidden(ctx)) continue;
            if (Integer.valueOf(-1).equals(InputSources.mapped(config.inputSources, info.getId()))) continue;
            if (info.getParentId() != null && ids.contains(info.getParentId())) continue;
            Port p = new Port();
            p.id = info.getId();
            p.hdmi = info.getType() == TvInputInfo.TYPE_HDMI;
            String label = labels.get(info.getId());
            if (label == null || "null".equals(label)) label = info.getId();
            if (p.hdmi && !label.toUpperCase(Locale.ROOT).contains("HDMI")) label = "HDMI " + label;
            p.label = label;
            TvInputInfo d = device.get(p.id);
            CharSequence name = d != null ? InputNames.tidy(d.loadCustomLabel(ctx)) : null;
            if (name == null) name = InputNames.tidy(info.loadCustomLabel(ctx));
            if ((name == null || name.length() == 0) && d != null) name = d.loadLabel(ctx);
            p.systemName = name == null || name.length() == 0 || name.toString().equals(label) ? null : name.toString();
            p.switchId = d != null ? d.getId() : p.id;
            // As in showInputs: no HDMI state when the ports' own is bogus, but a CEC device keeps its own where only that is right.
            p.state = p.hdmi && bogus && (d == null || !config.inputsCecStateOnly) ? -1 : state(tim, p.switchId);
            out.add(p);
        }
        return out;
    }

    static int state(TvInputManager tim, String id) {
        try {
            return tim.getInputState(id);
        } catch (RuntimeException e) {
            return -1;
        }
    }

    private String stateLabel(int state) {
        switch (state) {
            case TvInputManager.INPUT_STATE_CONNECTED: return s(R.string.center_input_connected);
            case TvInputManager.INPUT_STATE_CONNECTED_STANDBY: return s(R.string.center_input_standby);
            case TvInputManager.INPUT_STATE_DISCONNECTED: return s(R.string.center_input_disconnected);
            default: return "";
        }
    }

    // ---- facts for About and the top level ----

    /** 1 Wi-Fi, 2 wired, 0 neither. */
    private int network() {
        try {
            ConnectivityManager cm = getSystemService(ConnectivityManager.class);
            NetworkCapabilities caps = cm == null ? null : cm.getNetworkCapabilities(cm.getActiveNetwork());
            if (caps == null) return 0;
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) return 2;
            return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ? 1 : 0;
        } catch (RuntimeException e) {
            return 0;
        }
    }

    private String ip() {
        try {
            ConnectivityManager cm = getSystemService(ConnectivityManager.class);
            Network n = cm == null ? null : cm.getActiveNetwork();
            LinkProperties lp = n == null ? null : cm.getLinkProperties(n);
            if (lp == null) return null;
            for (LinkAddress a : lp.getLinkAddresses()) {
                if (a.getAddress() instanceof Inet4Address) return a.getAddress().getHostAddress();
            }
        } catch (RuntimeException ignored) {
            // no network service: leave the row out
        }
        return null;
    }

    /** Installed memory as the box says it, rounded up: the kernel keeps some for itself. */
    private String memory() {
        ActivityManager am = getSystemService(ActivityManager.class);
        if (am == null) return "";
        ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
        am.getMemoryInfo(mi);
        return (long) Math.ceil(mi.totalMem / (1024.0 * 1024 * 1024)) + " GB";
    }

    private String storage() {
        try {
            StatFs fs = new StatFs(Environment.getDataDirectory().getPath());
            return getString(R.string.center_about_storage_value,
                    Formatter.formatShortFileSize(this, fs.getAvailableBytes()),
                    Formatter.formatShortFileSize(this, fs.getTotalBytes()));
        } catch (RuntimeException e) {
            return "";
        }
    }

    @SuppressWarnings("deprecation")
    private String display() {
        Display d = getWindowManager().getDefaultDisplay();
        Display.Mode m = d.getMode();
        return String.format(Locale.ROOT, "%d × %d · %d Hz",
                m.getPhysicalWidth(), m.getPhysicalHeight(), Math.round(m.getRefreshRate()));
    }

    private String version() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (PackageManager.NameNotFoundException e) {
            return "";
        }
    }

    // ---- views ----

    /** Fades the list out, rebuilds it, and slides it back in: from the right going deeper, from the left going back. */
    private void swap(int direction, Runnable build) {
        Runnable rebuild = () -> {
            list.removeAllViews();
            views.clear();
            build.run();
        };
        list.animate().cancel();
        pageTitle.animate().cancel();
        if (direction == 0 || !motion || list.getChildCount() == 0) {
            list.setAlpha(1f);
            list.setTranslationX(0f);
            pageTitle.setAlpha(1f);
            rebuild.run();
            return;
        }
        // withLayer: the rows are drawn once into a layer that then fades and slides. Fading the list itself
        // redraws every row into an offscreen buffer on every frame, about 15 ms a frame on this TV's GPU.
        pageTitle.animate().alpha(0f).setDuration(110).withLayer().start();
        list.animate().alpha(0f).translationX(-dp(18) * direction).setDuration(110)
                .setInterpolator(new DecelerateInterpolator()).withLayer()
                .withEndAction(() -> {
                    rebuild.run();
                    list.setTranslationX(dp(24) * direction);
                    list.animate().alpha(1f).translationX(0f).setDuration(220)
                            .setInterpolator(new DecelerateInterpolator(1.6f)).withLayer().start();
                    pageTitle.animate().alpha(1f).setDuration(220).withLayer().start();
                }).start();
    }

    private void section(int title, boolean first) {
        TextView t = text(s(title), 17, 0x8CFFFFFF, true);
        t.setPaddingRelative(dp(8), 0, 0, 0);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(first ? 4 : 30);
        lp.bottomMargin = dp(2);
        list.addView(t, lp);
    }

    /** Space between groups of rows, where tvOS puts a little air instead of a heading. */
    private void gap() {
        list.addView(new View(this), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(22)));
    }

    /** A top-level row: its symbol fills the left card while it has focus. */
    private void entry(String key, int icon, int label, String value, int desc, Runnable click) {
        row(key, s(label), value, true, s(desc), click, () -> glyph(icon));
    }

    private void info(String key, int label, String value) {
        row(key, s(label), value, false, value, null, null);
    }

    /** A rounded row: label, value and a chevron (or nothing). It turns white, lifts and explains itself on focus. */
    private View row(String key, String label, String value, boolean chevron, String desc,
                     Runnable click, Runnable onFocus) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setFocusable(true);
        r.setClickable(true);
        r.setMinimumHeight(dp(66));
        r.setPaddingRelative(dp(28), dp(10), dp(24), dp(10));
        GradientDrawable bg = solid(ROW_BG, 14);
        r.setBackground(bg);
        TextView l = text(label, 22, TEXT, false);
        l.setSingleLine(true);
        l.setEllipsize(TextUtils.TruncateAt.END);
        r.addView(l, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView v = text(value == null ? "" : value, 20, VALUE, false);
        v.setSingleLine(true);
        v.setEllipsize(TextUtils.TruncateAt.END);
        v.setMaxWidth(dp(300));
        LinearLayout.LayoutParams vp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        vp.setMarginStart(dp(16));
        r.addView(v, vp);
        TextView tail = text(chevron ? "›" : "", 30, VALUE, false);
        tail.setPaddingRelative(dp(chevron ? 14 : 0), 0, 0, dp(3));
        r.addView(tail, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        ImageView mark = new ImageView(this);
        mark.setImageResource(R.drawable.ic_appearance_check);
        mark.setVisibility(View.GONE);
        mark.setImageTintList(ColorStateList.valueOf(TEXT));
        LinearLayout.LayoutParams mp = new LinearLayout.LayoutParams(dp(26), dp(26));
        mp.setMarginStart(dp(12));
        r.addView(mark, mp);
        r.setTag(mark);
        r.setOnFocusChangeListener((view, focused) -> {
            bg.setColor(focused ? ROW_BG_FOCUSED : ROW_BG);
            l.setTextColor(focused ? TEXT_FOCUSED : TEXT);
            v.setTextColor(focused ? VALUE_FOCUSED : VALUE);
            tail.setTextColor(focused ? VALUE_FOCUSED : VALUE);
            mark.setImageTintList(ColorStateList.valueOf(focused ? TEXT_FOCUSED : TEXT));
            lift(view, focused, 1.035f);
            if (focused) {
                focusedKey = key;
                describe(label, desc);
                if (onFocus != null) onFocus.run();
            }
        });
        if (click != null) r.setOnClickListener(x -> click.run());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(10);
        list.addView(r, lp);
        views.put(key, r);
        return r;
    }

    private static void check(View row, boolean on) {
        ((View) row.getTag()).setVisibility(on ? View.VISIBLE : View.GONE);
    }

    /** The left card's symbol: one of ours, tinted white, with a short fade when it changes. */
    private void glyph(int res) {
        if (res == glyphRes) return;
        glyphRes = res;
        glyph.setImageTintList(ColorStateList.valueOf(0xFFFFFFFF));
        glyph.setImageResource(res);
        fadeGlyph();
    }

    /** An app's own icon, in its own colours. */
    private void glyph(Drawable icon) {
        glyphRes = 0;
        glyph.setImageTintList(null);
        glyph.setImageDrawable(icon);
        fadeGlyph();
    }

    private void fadeGlyph() {
        glyph.animate().cancel();
        if (!motion) {
            glyph.setAlpha(1f);
            return;
        }
        glyph.setAlpha(0.35f);
        glyph.animate().alpha(1f).setDuration(180).start();
    }

    /** A 16:9 thumbnail with its name and time of day under it; the chosen one carries a checkmark. */
    private View wallpaperCard(String key, boolean selected) {
        if (ADD.equals(key)) return addCard();
        File file = AUTO.equals(key) ? autoWallpaper() : NONE.equals(key) ? null : find(key);
        String title = wallpaperLabel(AUTO.equals(key) ? null : key);
        String sub = AUTO.equals(key) || NONE.equals(key) ? "" : mood(key);

        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setFocusable(true);
        c.setClickable(true);
        c.setClipChildren(false);
        c.setClipToPadding(false);

        FrameLayout frame = new FrameLayout(this);
        frame.setBackground(solid(0xFF23262E, 14));
        rounded(frame, 14);
        ImageView img = new ImageView(this);
        img.setScaleType(ImageView.ScaleType.CENTER_CROP);
        frame.addView(img, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        if (file != null) thumb(file, b -> { if (b != null) img.setImageBitmap(b); });
        if (AUTO.equals(key) && !config.wallpaperMoods.isEmpty()) {
            TextView badge = text(s(R.string.appearance_wallpaper_auto_badge), 15, 0xFFFFFFFF, true);
            badge.setBackground(solid(0x99000000, 12));
            badge.setPadding(dp(12), dp(4), dp(12), dp(4));
            FrameLayout.LayoutParams bp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.START);
            bp.setMargins(dp(12), dp(12), 0, 0);
            frame.addView(badge, bp);
        }
        if (selected) {
            ImageView mark = new ImageView(this);
            mark.setImageResource(R.drawable.ic_appearance_check);
            mark.setImageTintList(ColorStateList.valueOf(0xFF16161A));
            mark.setBackground(circle(0xFFFFFFFF));
            mark.setPadding(dp(5), dp(5), dp(5), dp(5));
            FrameLayout.LayoutParams mp = new FrameLayout.LayoutParams(dp(34), dp(34), Gravity.TOP | Gravity.END);
            mp.setMargins(0, dp(12), dp(12), 0);
            frame.addView(mark, mp);
        }
        c.addView(frame, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(150)));
        frame.post(() -> {
            ViewGroup.LayoutParams lp = frame.getLayoutParams();
            int h = Math.round(frame.getWidth() * 9f / 16f);
            if (h > 0 && lp.height != h) {
                lp.height = h;
                frame.setLayoutParams(lp);
            }
        });

        TextView t = text(title, 19, 0xCCFFFFFF, false);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tp.topMargin = dp(12);
        c.addView(t, tp);
        TextView st = text(sub, 15, 0x80FFFFFF, false);
        if (sub.isEmpty()) st.setVisibility(View.GONE);
        c.addView(st);

        GradientDrawable ring = new GradientDrawable();
        ring.setCornerRadius(dp(14));
        ring.setStroke(dp(4), 0xFFFFFFFF);
        c.setOnFocusChangeListener((view, focused) -> {
            frame.setForeground(focused ? ring : null);
            t.setTextColor(focused ? 0xFFFFFFFF : 0xCCFFFFFF);
            lift(frame, focused, 1.06f);
            if (focused) {
                focusedKey = key;
                describe(title, AUTO.equals(key) ? s(R.string.appearance_desc_wallpaper) : sub);
                setPreview(file);
            }
        });
        c.setOnClickListener(x -> selectWallpaper(key));
        views.put(key, c);
        return c;
    }

    /** tvOS-like lift: a quick scale with a slight overshoot and a soft shadow. */
    private void lift(View v, boolean on, float scale) {
        v.setElevation(on ? dp(14) : 0f);
        float s = on ? scale : 1f;
        if (!motion) {
            v.setScaleX(s);
            v.setScaleY(s);
            return;
        }
        v.animate().scaleX(s).scaleY(s).setDuration(on ? 240 : 160)
                .setInterpolator(on ? new OvershootInterpolator(1.4f) : new DecelerateInterpolator()).start();
    }

    private void describe(String title, String body) {
        descTitle.setText(title);
        descBody.setText(body == null ? "" : body);
    }

    /**
     * The left pane stops 52dp above the screen's edge, and a line below that is cut off unseen: under a
     * two-line title only two lines of description fit. So the description ends in "…" on the last line
     * that fits, measured the way the TextView lays it out.
     */
    private void fitDescription() {
        CharSequence text = descBody.getText();
        int width = descBody.getWidth() - descBody.getTotalPaddingLeft() - descBody.getTotalPaddingRight();
        int room = leftPane.getHeight() - leftPane.getPaddingBottom() - descBody.getTop()
                - descBody.getTotalPaddingTop() - descBody.getTotalPaddingBottom();
        if (width <= 0 || room <= 0 || text.length() == 0) return;
        StaticLayout all = bodyLayout(text, width, Integer.MAX_VALUE);
        int fit = Integer.MAX_VALUE;
        if (all.getHeight() > room) {
            fit = Math.max(1, all.getLineCount() - 1);
            while (fit > 1 && bodyLayout(text, width, fit).getHeight() > room) fit--;
        }
        if (descBody.getMaxLines() != fit) descBody.setMaxLines(fit);   // it lays out again; the same room gives the same answer
    }

    private StaticLayout bodyLayout(CharSequence text, int width, int maxLines) {
        StaticLayout.Builder b = StaticLayout.Builder.obtain(text, 0, text.length(), descBody.getPaint(), width)
                .setLineSpacing(descBody.getLineSpacingExtra(), descBody.getLineSpacingMultiplier())
                .setIncludePad(descBody.getIncludeFontPadding())
                .setBreakStrategy(descBody.getBreakStrategy())
                .setHyphenationFrequency(descBody.getHyphenationFrequency())
                .setEllipsize(TextUtils.TruncateAt.END)
                .setMaxLines(maxLines);
        if (Build.VERSION.SDK_INT >= 28) b.setUseLineSpacingFromFallbacks(descBody.isFallbackLineSpacing());
        return b.build();
    }

    /** A sketch of the top row on the preview card: that many tiles, on a band as solid as the dock's. */
    private void mock(int columns, int opacity) {
        previewDock.removeAllViews();
        previewDock.setBackground(solid(Color.argb(Math.round(255 * 0.28f * opacity / 100f), 255, 255, 255), 10));
        int height = dp(columns <= 5 ? 26 : 20);
        for (int i = 0; i < columns; i++) {
            View tile = new View(this);
            tile.setBackground(solid(i == 0 ? 0xF2FFFFFF : 0x9EFFFFFF, 5));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, height, 1f);
            lp.setMargins(dp(4), 0, dp(4), 0);
            previewDock.addView(tile, lp);
        }
    }

    // ---- wallpapers ----

    private String choice() {
        return choices.getString(Config.WALLPAPER_CHOICE_KEY, null);
    }

    private File find(String name) {
        if (name == null || name.isEmpty()) return null;
        for (File f : images) if (f.getName().equals(name) || f.getPath().equals(name)) return f;
        return null;
    }

    /** What Home shows: the pinned picture, nothing, or the theme's own (the picture the rotation last showed). */
    private File displayedWallpaper() {
        String choice = choice();
        if (NONE.equals(choice)) return null;
        File pinned = find(choice);
        return pinned != null ? pinned : autoWallpaper();
    }

    private File autoWallpaper() {
        File shown = find(getSharedPreferences("wallpaper_rotation", MODE_PRIVATE).getString("image", ""));
        if (shown != null) return shown;
        if (config.wallpaper != null && config.wallpaper.isFile()) return config.wallpaper;
        return images.isEmpty() ? null : images.get(0);
    }

    private String wallpaperLabel(String key) {
        if (key == null) return s(config.wallpaperMoods.isEmpty() ? R.string.wallpaper_theme_default
                : R.string.appearance_wallpaper_auto);
        if (NONE.equals(key)) return s(R.string.appearance_wallpaper_none);
        String caption = captions.get(key);
        if (caption != null && !caption.trim().isEmpty()) return caption.trim();
        String original = imported.get(key);   // a copy renamed from its original, such as a Chinese name
        if (original != null && !original.equals(key)) return MediaImports.stem(original);
        String name = key.replaceFirst("\\.[A-Za-z]+$", "").replaceFirst("^[0-9]+[-_]", "").replace('-', ' ').replace('_', ' ');
        return name.isEmpty() ? key : Character.toUpperCase(name.charAt(0)) + name.substring(1);
    }

    private String mood(String name) {
        Map<String, Set<String>> moods = config.wallpaperMoods;
        if (moods.isEmpty()) return "";
        Set<String> s = moods.get(WallpaperMood.MORNING);
        if (s != null && s.contains(name)) return s(R.string.appearance_mood_morning);
        s = moods.get(WallpaperMood.EVENING);
        if (s != null && s.contains(name)) return s(R.string.appearance_mood_evening);
        s = moods.get(WallpaperMood.NIGHT);
        if (s != null && s.contains(name)) return s(R.string.appearance_mood_night);
        s = moods.get(WallpaperMood.ANY);
        if (s != null && s.contains(name)) return s(R.string.appearance_mood_any);
        return "";
    }

    private void setPreview(File f) {
        previewFile = f;
        if (f == null) {
            preview.setImageDrawable(null);
            return;
        }
        thumb(f, b -> {
            if (Objects.equals(previewFile, f)) preview.setImageBitmap(b);
        });
    }

    private void setBackdrop(File f) {
        backdropFile = f;
        if (f == null) {
            backdrop.setImageDrawable(null);
            return;
        }
        if (!config.photoHome) {
            thumb(f, b -> {
                if (Objects.equals(backdropFile, f)) backdrop.setImageBitmap(b);
            });
            return;
        }
        // photo_home: the same picture, blurred, as if Home sat behind frosted glass.
        String key = f.getAbsolutePath() + "#blur";
        Bitmap cached = thumbs.get(key);
        if (cached != null) {
            backdrop.setImageBitmap(cached);
            return;
        }
        thumb(f, b -> {
            if (b == null || !Objects.equals(backdropFile, f)) return;
            try {
                decoder.execute(() -> {
                    Bitmap blurred = b.copy(Bitmap.Config.ARGB_8888, true);
                    if (blurred != null) Blur.box(blurred, 5, 3);
                    main.post(() -> {
                        if (isDestroyed() || blurred == null) return;
                        thumbs.put(key, blurred);
                        if (Objects.equals(backdropFile, f)) backdrop.setImageBitmap(blurred);
                    });
                });
            } catch (RuntimeException ignored) {
                // the page is closing
            }
        });
    }

    /** A screen-width/4 copy of the picture, decoded off the main thread and kept for this page's life. */
    private void thumb(File f, Consumer<Bitmap> use) {
        String key = f.getAbsolutePath();
        Bitmap cached = thumbs.get(key);
        if (cached != null) {
            use.accept(cached);
            return;
        }
        try {
            decoder.execute(() -> {
                Bitmap b = decode(f, 480);
                main.post(() -> {
                    if (isDestroyed()) return;
                    if (b != null) thumbs.put(key, b);
                    use.accept(b);
                });
            });
        } catch (RuntimeException ignored) {
            // the page is closing
        }
    }

    private static Bitmap decode(File f, int width) {
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(f.getPath(), bounds);
            if (bounds.outWidth <= 0) return null;
            int sample = 1;
            while (bounds.outWidth / (sample * 2) >= width) sample *= 2;
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inSampleSize = sample;
            o.inPreferredConfig = Bitmap.Config.RGB_565;
            return BitmapFactory.decodeFile(f.getPath(), o);
        } catch (RuntimeException | OutOfMemoryError e) {
            return null;
        }
    }

    // ---- photos and videos from the TV's storage ----

    private void loadImages() {
        File dir = Config.dir(this);
        File folder = dir == null ? null : new File(dir, "wallpapers");
        images = new ArrayList<>(WallpaperRotation.images(folder));
        File single = dir == null ? null : new File(dir, Config.WALLPAPER_NAME);
        if (single != null && single.isFile()) images.add(0, single);
        Map<String, String> read = WallpaperCaptions.read(folder);
        captions = read != null ? read : new HashMap<>();
        imported = MediaImports.originals(this, false);
    }

    /** The Wallpaper page's last card: a plus that opens the photos on the TV's storage. */
    private View addCard() {
        String title = s(R.string.import_add_photos);
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setFocusable(true);
        c.setClickable(true);
        c.setClipChildren(false);
        c.setClipToPadding(false);
        FrameLayout frame = new FrameLayout(this);
        frame.setBackground(solid(0xFF3E444D, 14));   // opaque: the lift's shadow would show through a see-through one
        rounded(frame, 14);
        TextView plus = text("+", 54, 0xD9FFFFFF, false);
        plus.setGravity(Gravity.CENTER);
        frame.addView(plus, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        c.addView(frame, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(150)));
        sixteenByNine(frame);
        TextView t = text(title, 19, 0xCCFFFFFF, false);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tp.topMargin = dp(12);
        c.addView(t, tp);
        GradientDrawable ring = new GradientDrawable();
        ring.setCornerRadius(dp(14));
        ring.setStroke(dp(4), 0xFFFFFFFF);
        c.setOnFocusChangeListener((view, focused) -> {
            frame.setForeground(focused ? ring : null);
            t.setTextColor(focused ? 0xFFFFFFFF : 0xCCFFFFFF);
            lift(frame, focused, 1.06f);
            if (focused) {
                focusedKey = ADD;
                describe(title, s(R.string.import_desc_photos));
                setPreview(displayedWallpaper());
            }
        });
        c.setOnClickListener(x -> go(PAGE_IMPORT_PHOTOS, ADD));
        views.put(ADD, c);
        return c;
    }

    /** Photos for Home, or videos for the screen saver, from the TV and USB drives: OK adds one, OK again takes it out. */
    private void buildImport(boolean video, String focusKey) {
        String title = s(video ? R.string.import_videos_title : R.string.import_photos_title);
        pageTitle.setText(title);
        describe(title, s(video ? R.string.import_desc_videos : R.string.import_desc_photos));
        if (video) {
            setPreview(null);
        } else {
            setPreview(displayedWallpaper());
            mock(config.columns, config.dockOpacity);
        }
        if (!MediaImports.allowed(this)) {
            row("allow", s(R.string.import_allow), "", true, s(R.string.import_desc_allow), this::askMedia, null);
            focus(focusKey, "allow");
            if (!mediaAsked) askMedia();
            return;
        }
        TextView loading = text(s(R.string.import_looking), 20, VALUE, false);
        loading.setPaddingRelative(dp(8), dp(24), 0, 0);
        list.addView(loading);
        int token = pageToken;
        Context app = getApplicationContext();
        try {
            decoder.execute(() -> {
                List<MediaImports.Item> items = MediaImports.list(app, video);
                Map<String, String> clipNames = video ? WallpaperCaptions.read(Aerials.folder(app)) : null;
                main.post(() -> {
                    if (isDestroyed() || token != pageToken) return;
                    list.removeView(loading);
                    if (video) videoCaptions = clipNames != null ? clipNames : new HashMap<>();
                    showMedia(items, video, focusKey);
                });
            });
        } catch (RuntimeException ignored) {
            // the page is closing
        }
    }

    private void showMedia(List<MediaImports.Item> items, boolean video, String focusKey) {
        if (items.isEmpty()) {
            row("none", s(video ? R.string.import_none_videos : R.string.import_none_photos), "", false,
                    s(R.string.import_desc_none), null, null);
            focus(null, null);
            return;
        }
        LinearLayout line = null;
        View focus = null;
        int originals = 0;
        for (int i = 0; i < items.size(); i++) {
            if (i % IMPORT_COLUMNS == 0) {
                line = new LinearLayout(this);
                line.setOrientation(LinearLayout.HORIZONTAL);
                line.setClipChildren(false);
                line.setClipToPadding(false);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                lp.topMargin = dp(i == 0 ? 8 : 22);
                list.addView(line, lp);
            }
            MediaImports.Item it = items.get(i);
            if (it.uri != null) originals++;
            View card = mediaCard(it);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i % IMPORT_COLUMNS != 0) lp.setMarginStart(dp(20));
            line.addView(card, lp);
            if (it.key.equals(focusKey)) focus = card;
        }
        for (int k = items.size() % IMPORT_COLUMNS; k != 0 && k < IMPORT_COLUMNS; k++) {   // the last ones keep their width
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, 1, 1f);
            lp.setMarginStart(dp(20));
            line.addView(new View(this), lp);
        }
        if (originals >= MediaImports.LIMIT) {
            TextView more = text(getString(R.string.import_more, MediaImports.LIMIT), 15, 0x80FFFFFF, false);
            more.setPaddingRelative(dp(8), dp(26), 0, dp(8));
            list.addView(more);
        }
        if (focus == null) scroll.scrollTo(0, 0);
        (focus != null ? focus : views.get(items.get(0).key)).requestFocus();
        loadMediaThumbs(items);
    }

    /** A thumbnail with its name and where it is: a check while it is added, the copy's progress while it is made. */
    private View mediaCard(MediaImports.Item it) {
        String title = mediaTitle(it);
        String line = mediaLine(it);
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setFocusable(true);
        c.setClickable(true);
        c.setClipChildren(false);
        c.setClipToPadding(false);

        FrameLayout frame = new FrameLayout(this);
        frame.setBackground(solid(0xFF23262E, 12));
        rounded(frame, 12);
        ImageView img = new ImageView(this);
        img.setScaleType(ImageView.ScaleType.CENTER_CROP);
        frame.addView(img, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        Bitmap cached = mediaThumbs.get(it.key);
        if (cached != null) img.setImageBitmap(cached);
        ImageView placeholder = new ImageView(this);   // until the frame comes, a video shows it is one
        placeholder.setImageResource(R.drawable.glyph_player);
        placeholder.setImageTintList(ColorStateList.valueOf(0x59FFFFFF));
        frame.addView(placeholder, new FrameLayout.LayoutParams(dp(40), dp(40), Gravity.CENTER));
        placeholder.setVisibility(it.video && cached == null ? View.VISIBLE : View.GONE);
        if (it.video && it.durationMs > 0) {
            TextView time = text(DateUtils.formatElapsedTime(it.durationMs / 1000), 12, 0xFFFFFFFF, true);
            time.setBackground(solid(0x99000000, 8));
            time.setPadding(dp(7), dp(3), dp(7), dp(3));
            FrameLayout.LayoutParams tl = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.END);
            tl.setMargins(0, 0, dp(8), dp(8));
            frame.addView(time, tl);
        }
        ImageView badge = new ImageView(this);
        badge.setImageResource(R.drawable.ic_appearance_check);
        badge.setImageTintList(ColorStateList.valueOf(0xFF16161A));
        badge.setBackground(circle(0xFFFFFFFF));
        badge.setPadding(dp(4), dp(4), dp(4), dp(4));
        FrameLayout.LayoutParams bp = new FrameLayout.LayoutParams(dp(26), dp(26), Gravity.TOP | Gravity.END);
        bp.setMargins(0, dp(8), dp(8), 0);
        frame.addView(badge, bp);
        badge.setVisibility(it.copy != null ? View.VISIBLE : View.GONE);
        c.addView(frame, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(90)));
        sixteenByNine(frame);

        TextView t = text(title, 16, 0xCCFFFFFF, false);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tp.topMargin = dp(10);
        c.addView(t, tp);
        Integer running = MediaImports.progress(it.key);
        TextView st = text(running != null ? busyText(running) : line, 13, 0x80FFFFFF, false);
        st.setSingleLine(true);
        st.setEllipsize(TextUtils.TruncateAt.END);
        st.setPadding(0, dp(3), 0, 0);
        c.addView(st);

        MediaCard mc = new MediaCard();
        mc.item = it;
        mc.image = img;
        mc.placeholder = placeholder;
        mc.badge = badge;
        mc.sub = st;
        mc.title = title;
        mc.line = line;
        mediaCards.put(it.key, mc);

        GradientDrawable ring = new GradientDrawable();
        ring.setCornerRadius(dp(12));
        ring.setStroke(dp(3), 0xFFFFFFFF);
        c.setOnFocusChangeListener((view, focused) -> {
            frame.setForeground(focused ? ring : null);
            t.setTextColor(focused ? 0xFFFFFFFF : 0xCCFFFFFF);
            lift(frame, focused, 1.06f);
            if (focused) {
                focusedKey = it.key;
                describe(title, mediaDesc(it));
                previewMedia(it);
            }
        });
        c.setOnClickListener(x -> toggleMedia(mc));
        views.put(it.key, c);
        return c;
    }

    private void toggleMedia(MediaCard mc) {
        MediaImports.Item it = mc.item;
        if (MediaImports.busy(it.key)) return;
        if (it.copy == null) {
            if (it.uri == null) return;   // nothing left to copy from
            mc.sub.setText(busyText(-1));
            MediaImports.add(this, it);
            return;
        }
        long now = SystemClock.uptimeMillis();
        if (it.uri == null && !(it.key.equals(armedKey) && now - armedAt < 4000)) {
            armedKey = it.key;
            armedAt = now;
            toast(R.string.import_press_again);
            return;
        }
        armedKey = null;
        if (!MediaImports.remove(this, it)) {
            toast(R.string.import_remove_failed);
            return;
        }
        mc.badge.setVisibility(View.GONE);
        describe(mc.title, mediaDesc(it));
        toast(it.video ? R.string.import_removed_video : R.string.import_removed_photo);
        mediaChanged(it.video);
    }

    /** After a copy came or went: Home and the Wallpaper page see the photos again, and the caller rebuilds. */
    private void mediaChanged(boolean video) {
        if (video) return;   // nothing in the settings changed; the hub counts the folder again when it is back
        loadImages();
        changed();
        setBackdrop(displayedWallpaper());
    }

    /** Android's own question; once it was turned down for good, the launcher's App info, where it is allowed. */
    private void askMedia() {
        mediaAsked = true;
        String[] wanted = MediaImports.permissions();
        if (mediaDenied && !shouldShowRequestPermissionRationale(wanted[0])) {
            open(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", getPackageName(), null)));
            return;
        }
        requestPermissions(wanted, MEDIA_REQUEST);
    }

    private void loadMediaThumbs(List<MediaImports.Item> items) {
        int token = mediaToken;
        Context app = getApplicationContext();
        for (MediaImports.Item it : items) {
            if (mediaThumbs.containsKey(it.key)) continue;
            if (it.video) {
                Runnable job = new FrameJob(it, token);
                waitingFrames.put(it.key, job);
                FRAMES.execute(job);
                continue;
            }
            try {
                thumbnailer.execute(() -> {
                    if (token != mediaToken) return;
                    Bitmap b = small(MediaImports.thumbnail(app, it, 320, 180));
                    main.post(() -> {
                        if (isDestroyed() || token != mediaToken || b == null) return;
                        mediaThumbs.put(it.key, b);
                        MediaCard mc = mediaCards.get(it.key);
                        if (mc != null) {
                            mc.image.setImageBitmap(b);
                            mc.placeholder.setVisibility(View.GONE);
                        }
                        if (it.key.equals(previewKey) && preview.getDrawable() == null) preview.setImageBitmap(b);
                    });
                });
            } catch (RuntimeException e) {
                return;   // the page is closing
            }
        }
    }

    /**
     * The focused one on the left card: its thumbnail at once, a sharper picture a moment later. A video whose frame
     * is not taken yet goes to the front of the line, and its job puts the frame here.
     */
    private void previewMedia(MediaImports.Item it) {
        previewKey = it.key;
        previewFile = null;
        setPreview(mediaThumbs.get(it.key), it.video);
        if (it.video && waitingFrames.containsKey(it.key)) {
            hurry(it.key);
            return;
        }
        Context app = getApplicationContext();
        try {
            previewer.execute(() -> {
                if (!it.key.equals(previewKey)) return;
                Bitmap b = it.video ? MediaImports.keptFrame(app, it) : MediaImports.thumbnail(app, it, 960, 540);
                main.post(() -> {
                    if (!isDestroyed() && b != null && it.key.equals(previewKey)) setPreview(b, it.video);
                });
            });
        } catch (RuntimeException ignored) {
            // the page is closing
        }
    }

    /** The left card's picture; a video with none yet shows its play mark. */
    private void setPreview(Bitmap b, boolean video) {
        if (b == null && video) {
            Drawable mark = getDrawable(R.drawable.glyph_player).mutate();
            mark.setTint(0x40FFFFFF);
            preview.setScaleType(ImageView.ScaleType.CENTER);
            preview.setImageDrawable(mark);
            return;
        }
        preview.setScaleType(ImageView.ScaleType.CENTER_CROP);
        preview.setImageBitmap(b);
    }

    /** One video's frame, taken on the shared line; it fills the card, and the left side when that video is focused. */
    private final class FrameJob implements Runnable {
        private final MediaImports.Item item;
        private final int token;

        FrameJob(MediaImports.Item item, int token) {
            this.item = item;
            this.token = token;
        }

        @Override
        public void run() {
            waitingFrames.remove(item.key, this);
            if (token != mediaToken || isDestroyed()) return;
            Bitmap frame = MediaImports.videoFrame(getApplicationContext(), item);
            Bitmap card = null;
            if (frame != null) {
                Bitmap s = MediaImports.scaled(frame, 320);
                card = s == frame ? frame.copy(Bitmap.Config.RGB_565, false) : small(s);
            }
            Bitmap thumb = card;
            main.post(() -> {
                if (isDestroyed() || token != mediaToken || thumb == null) return;
                mediaThumbs.put(item.key, thumb);
                MediaCard mc = mediaCards.get(item.key);
                if (mc != null) {
                    mc.image.setImageBitmap(thumb);
                    mc.placeholder.setVisibility(View.GONE);
                }
                if (item.key.equals(previewKey)) setPreview(frame, true);
            });
        }
    }

    /** The focused video's frame next: out of its place in the line, to the front. */
    private void hurry(String key) {
        Runnable job = waitingFrames.get(key);
        if (job != null && FRAMES.remove(job)) ((LinkedBlockingDeque<Runnable>) FRAMES.getQueue()).offerFirst(job);
    }

    /** Takes this page's frames out of the line; the one being taken finishes. */
    private void dropFrames() {
        for (Runnable job : waitingFrames.values()) FRAMES.remove(job);
        waitingFrames.clear();
    }

    /** A thumbnail kept in RGB_565, half the memory: a USB drive's page can hold a hundred of them. */
    private static Bitmap small(Bitmap b) {
        if (b == null || b.getConfig() != Bitmap.Config.ARGB_8888) return b;
        Bitmap c = b.copy(Bitmap.Config.RGB_565, false);
        if (c == null) return b;
        b.recycle();
        return c;
    }

    private String mediaTitle(MediaImports.Item it) {
        Map<String, String> names = it.video ? videoCaptions : captions;
        String caption = it.copy != null ? names.get(it.copy.getName()) : null;
        if (caption == null) caption = names.get(it.name);
        if (caption != null) {
            int bar = caption.indexOf('|');
            String place = (bar >= 0 ? caption.substring(0, bar) : caption).trim();
            if (!place.isEmpty()) return place;
        }
        return MediaImports.stem(it.name);
    }

    /** Under the thumbnail, short: a video's quality and size, a photo's folder; a USB drive says so first. */
    private String mediaLine(MediaImports.Item it) {
        if (it.uri == null) return s(R.string.import_source_gone);
        String what;
        if (it.video) {
            String quality = MediaImports.resolution(it.width, it.height);
            what = (quality.isEmpty() ? "" : quality + " · ") + Formatter.formatShortFileSize(this, it.size);
        } else {
            String folder = it.folder == null ? "" : it.folder.substring(it.folder.lastIndexOf('/') + 1);
            what = folder.isEmpty() ? s(it.removable ? R.string.import_usb : R.string.import_tv) : folder;
            if (!it.removable || folder.isEmpty()) return what;
        }
        return it.removable ? s(R.string.import_usb) + " · " + what : what;
    }

    /**
     * The left side, two lines, so a title on two lines still leaves room: what OK does, then where the original is
     * (its folder's last two levels).
     */
    private String mediaDesc(MediaImports.Item it) {
        int state = it.uri == null ? R.string.import_state_gone
                : it.copy != null ? (it.video ? R.string.import_state_video_in : R.string.import_state_photo_in)
                : (it.video ? R.string.import_state_video_out : R.string.import_state_photo_out);
        if (it.uri == null) return s(state);
        String where = s(it.removable ? R.string.import_usb : R.string.import_tv);
        String folder = it.folder == null ? "" : it.folder;
        String[] levels = folder.split("/");
        if (levels.length > 2) folder = "…/" + levels[levels.length - 2] + "/" + levels[levels.length - 1];
        return s(state) + "\n" + (folder.isEmpty() ? where : where + " · " + folder);
    }

    private String busyText(int percent) {
        return percent < 0 ? s(R.string.import_adding) : getString(R.string.import_copying, percent);
    }

    private String videoCount() {
        int n = Aerials.clips(this).size();
        return n > 0 ? getResources().getQuantityString(R.plurals.center_saver_aerial_count, n, n)
                : s(R.string.import_videos_none);
    }

    /** Keeps a card's picture 16:9 at whatever width its column gets. */
    private void sixteenByNine(View frame) {
        frame.post(() -> {
            ViewGroup.LayoutParams lp = frame.getLayoutParams();
            int h = Math.round(frame.getWidth() * 9f / 16f);
            if (h > 0 && lp.height != h) {
                lp.height = h;
                frame.setLayoutParams(lp);
            }
        });
    }

    private void toast(int res) {
        Toast.makeText(this, res, Toast.LENGTH_SHORT).show();
    }

    // ---- small helpers ----

    private String clockLabel(String format) {
        if ("12".equals(format)) return s(R.string.appearance_clock_12);
        if ("24".equals(format)) return s(R.string.appearance_clock_24);
        return s(R.string.appearance_clock_system);
    }

    private String idleLabel(int minutes) {
        return minutes <= 0 ? s(R.string.center_idle_never) : getString(R.string.center_idle_minutes, minutes);
    }

    private String kindLabel(String kind) {
        return s(Aerials.CLOCK.equals(kind) ? R.string.center_saver_clock : R.string.center_saver_aerial);
    }

    private String kindDesc() {
        return s(R.string.center_desc_saver_kind);
    }

    /** How many aerial videos the theme has, shown beside the Aerial choice. */
    private String aerialCount() {
        int n = Aerials.clips(this).size();
        return n > 0 ? getResources().getQuantityString(R.plurals.center_saver_aerial_count, n, n)
                : s(R.string.center_saver_aerial_none);
    }

    private String onOff(boolean on) {
        return s(on ? R.string.on : R.string.off);
    }

    private String s(int id) {
        return getString(id);
    }

    private int dp(float v) {
        return Math.round(v * density);
    }

    private TextView text(String value, float sp, int color, boolean medium) {
        TextView t = new TextView(this);
        t.setText(value);
        t.setTextSize(sp);
        t.setTextColor(color);
        t.setIncludeFontPadding(false);
        if (UiFont.active(this)) t.setTypeface(UiFont.get(this, medium ? R.string.font_medium : R.string.font_regular));
        else if (medium) t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return t;
    }

    private GradientDrawable solid(int color, float radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(radiusDp));
        return d;
    }

    private static GradientDrawable circle(int color) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(color);
        return d;
    }

    private void rounded(View v, float radiusDp) {
        float r = dp(radiusDp);
        v.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), r);
            }
        });
        v.setClipToOutline(true);
    }
}

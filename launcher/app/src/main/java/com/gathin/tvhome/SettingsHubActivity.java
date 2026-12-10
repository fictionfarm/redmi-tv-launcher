package com.gathin.tvhome;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Outline;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.tv.TvInputManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.StatFs;
import android.provider.Settings;
import android.text.TextUtils;
import android.text.format.Formatter;
import android.view.Gravity;
import android.view.KeyEvent;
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

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * settings_hub: Settings as a column of categories on glass with a page of cards beside it. Appearance compares its
 * choices side by side, each drawn as it would look (the glass material and edge as real glass over the wallpaper, the
 * focus styles as small moving rows). The TV settings an app can make through the calls the TV's own settings make
 * (TvControls: the picture mode and values, colour temperature, eye care, key tones, time, ADB and unknown sources) are made here, as chips,
 * sliders and switches; the rest are cards that show their value where the TV lets an app read it and open the TV's
 * own page or panel, marked with an arrow (NativeSettings). The launcher's own choices are saved as SettingsCenterActivity saves them, and its deeper pages
 * (wallpaper, inputs, about) are opened there, on the page.
 */
public final class SettingsHubActivity extends Activity {
    static final String EXTRA_CATEGORY = "com.gathin.tvhome.extra.HUB_CATEGORY";
    static final String APPEARANCE = "appearance";
    private static final String APPS = "apps", PICTURE = "picture", NETWORK = "network", INPUTS = "inputs",
            DEVICES = "devices", POWER = "power", SYSTEM = "system";
    private static final String[] CATEGORIES = {APPEARANCE, APPS, PICTURE, NETWORK, INPUTS, DEVICES, POWER, SYSTEM};
    private static final int[] CATEGORY_ICONS = {R.drawable.ic_appearance, R.drawable.ic_apps, R.drawable.ic_picture,
            R.drawable.ic_wifi, R.drawable.ic_input, R.drawable.ic_remote, R.drawable.ic_screensaver, R.drawable.ic_system};
    private static final int[] CATEGORY_LABELS = {R.string.hub_appearance, R.string.hub_apps, R.string.hub_picture,
            R.string.hub_network, R.string.hub_inputs, R.string.hub_devices, R.string.hub_power, R.string.hub_system};
    private static final int[] CATEGORY_NOTES = {R.string.hub_appearance_note, R.string.hub_apps_note,
            R.string.hub_picture_note, R.string.hub_network_note, R.string.hub_inputs_note, R.string.hub_devices_note,
            R.string.hub_power_note, R.string.hub_system_note};

    private static final String[] MATERIALS = {"clear", "standard", "frosted", "solid"};
    private static final int[] MATERIAL_LABELS = {R.string.hub_material_clear, R.string.hub_material_standard,
            R.string.hub_material_frosted, R.string.hub_material_solid};
    private static final String[] EDGES = {"none", "fine", "standard", "bright"};
    private static final int[] EDGE_LABELS = {R.string.hub_edge_none, R.string.hub_edge_fine, R.string.hub_edge_standard,
            R.string.hub_edge_bright};
    private static final String[] FOCUS = {"glass", "tvos", "lift"};
    private static final int[] FOCUS_LABELS = {R.string.hub_focus_glass, R.string.hub_focus_tvos, R.string.hub_focus_lift};
    private static final String[] CLOCKS = {"system", "12", "24"};
    private static final int[] COLUMNS = {4, 5, 6, 7};
    private static final int[] IDLE_MINUTES = {0, 5, 10, 15, 30};

    private static final int CENTER_REQUEST = 1, ADVANCED_REQUEST = 2;
    private static final int TEXT = 0xFFFFFFFF, TEXT_SOFT = 0xD9FFFFFF, TEXT_DIM = 0x99FFFFFF;
    private static final int DARK = 0xFF16161A, DARK_DIM = 0xFF5E5E66;
    private static final int CARD = 0x1AFFFFFF, CARD_FOCUSED = 0xFFFFFFFF;
    private static final int DISC = 0x1FFFFFFF, DISC_FOCUSED = 0x12000000;
    private static final int ON = 0xFF34C759;
    /** A card's mark: a page of this launcher, or the TV's own page or panel. */
    private static final String CHEVRON = "\u203A", OUT = "\u2197";

    private final Handler main = new Handler(Looper.getMainLooper());
    private SharedPreferences choices;
    private Config config;
    private float density;
    private boolean motion;

    private LinearLayout rail, content;
    private ScrollView scroll;
    private TextView title, note;
    private final Map<String, View> railItems = new LinkedHashMap<>();
    /** The cards on the page, by key, so a rebuilt page puts focus back on the same one. */
    private final Map<String, View> cards = new LinkedHashMap<>();
    /** Values the TV's own pages and panels can change: read again whenever this window has focus back. */
    private final List<Runnable> refreshers = new ArrayList<>();
    private String category;
    /** The category a move along the column is about to show (shown after a short pause, so a held key glides). */
    private String pending;
    private Runnable pendingBuild;
    private final Runnable showPending = () -> {
        if (pending != null) show(pending);
    };

    @Override
    protected void attachBaseContext(Context base) {
        super.attachBaseContext(LauncherLocale.wrap(base));
    }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        UiFont.install(this);
        density = getResources().getDisplayMetrics().density;
        choices = getSharedPreferences(Config.SETTINGS_NAME, MODE_PRIVATE);
        config = Config.load(this);
        motion = config.animations && !config.reducedMotion;
        setContentView(frame());
        String start = getIntent().getStringExtra(EXTRA_CATEGORY);
        if (start == null || !railItems.containsKey(start)) start = APPEARANCE;
        show(start);
        railItems.get(start).requestFocus();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) for (Runnable r : new ArrayList<>(refreshers)) r.run();
    }

    @Override
    protected void onDestroy() {
        main.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        View focus = getCurrentFocus();
        if (focus != null && inside(focus, content)) {
            focusRail();
            return;
        }
        finish();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK) return;
        // Switch to an input, or Reorder: Home does those, so hand them on and close.
        if (data != null && (data.hasExtra(SettingsCenterActivity.EXTRA_OPEN_INPUT)
                || data.getBooleanExtra(LauncherSettingsActivity.EXTRA_REORDER, false))) {
            setResult(RESULT_OK, data);
            finish();
            return;
        }
        setResult(RESULT_OK);
        config = Config.load(this);
        motion = config.animations && !config.reducedMotion;
        rebuild();
    }

    /**
     * The column and the cards keep focus to themselves: Left from a card's left edge goes back to its category,
     * Right from a category goes into its cards, and the other edges stop rather than jump across.
     */
    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        int key = event.getKeyCode();
        if (key == KeyEvent.KEYCODE_DPAD_LEFT || key == KeyEvent.KEYCODE_DPAD_RIGHT) {
            // A slider takes Left and Right for its value; Back leaves it for the column.
            View focus = getCurrentFocus();
            Object slider = focus == null ? null : focus.getTag(R.id.hub_slider);
            if (slider instanceof Slider) {
                if (event.getAction() == KeyEvent.ACTION_DOWN) {
                    ((Slider) slider).nudge(key == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : -1, event.getRepeatCount());
                } else if (event.getAction() == KeyEvent.ACTION_UP) {
                    ((Slider) slider).settle();
                }
                return true;
            }
        }
        if (event.getAction() == KeyEvent.ACTION_DOWN) {
            View focus = getCurrentFocus();
            int code = event.getKeyCode();
            int dir = code == KeyEvent.KEYCODE_DPAD_LEFT ? View.FOCUS_LEFT
                    : code == KeyEvent.KEYCODE_DPAD_RIGHT ? View.FOCUS_RIGHT
                    : code == KeyEvent.KEYCODE_DPAD_UP ? View.FOCUS_UP
                    : code == KeyEvent.KEYCODE_DPAD_DOWN ? View.FOCUS_DOWN : 0;
            if (focus != null && dir != 0) {
                if (inside(focus, content)) {
                    View next = focus.focusSearch(dir);
                    if (next == null || !inside(next, content)) {
                        if (dir == View.FOCUS_LEFT) focusRail();
                        else if (dir == View.FOCUS_UP) scroll.smoothScrollTo(0, 0);
                        return true;
                    }
                } else if (inside(focus, rail)) {
                    if (dir == View.FOCUS_RIGHT) {
                        enter();
                        return true;
                    }
                    if (dir == View.FOCUS_LEFT) return true;
                    View next = focus.focusSearch(dir);
                    if (next == null || !inside(next, rail)) return true;
                }
            }
        }
        return super.dispatchKeyEvent(event);
    }

    // ---- frame and column ----

    private View frame() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(0xFF0B0D12);
        ImageView back = new ImageView(this);
        back.setScaleType(ImageView.ScaleType.FIT_XY);
        Bitmap frost = Backdrop.frost();
        if (frost != null) back.setImageBitmap(frost);
        else back.setImageDrawable(new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{0xFF1B2333, 0xFF0D1018, 0xFF141A26}));
        root.addView(back, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        View scrim = new View(this);
        scrim.setBackground(new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{0x8C000000, 0xB3000000, 0xC2000000}));
        root.addView(scrim, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(dp(40), dp(34), dp(34), 0);
        row.setClipChildren(false);
        row.setClipToPadding(false);
        root.addView(row, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));

        rail = new LinearLayout(this);
        rail.setOrientation(LinearLayout.VERTICAL);
        rail.setPadding(dp(12), dp(20), dp(12), dp(14));
        rail.setClipChildren(false);
        rail.setClipToPadding(false);
        if (config.liquidGlass) LiquidGlass.install(rail, dp(28), true, true);
        else rail.setBackground(round(0x24FFFFFF, 28));
        TextView head = text(s(R.string.hub_title), 25, TEXT, true);
        head.setPaddingRelative(dp(14), 0, 0, dp(14));
        rail.addView(head);
        for (int i = 0; i < CATEGORIES.length; i++) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.topMargin = dp(4);
            rail.addView(railItem(CATEGORIES[i], CATEGORY_ICONS[i], CATEGORY_LABELS[i]), lp);
        }
        row.addView(rail, new LinearLayout.LayoutParams(dp(214), ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout right = new LinearLayout(this);
        right.setOrientation(LinearLayout.VERTICAL);
        // right clips its children: that is what keeps the scrolled cards inside the scroll view (a view's bounds
        // clip is its parent's clipChildren), so they pass under the title instead of over it.
        title = text("", 30, TEXT, true);
        title.setPaddingRelative(dp(14), dp(4), 0, 0);
        right.addView(title);
        note = text("", 15, TEXT_DIM, false);
        note.setPaddingRelative(dp(14), dp(9), dp(14), dp(4));
        right.addView(note);
        scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setVerticalFadingEdgeEnabled(true);
        scroll.setFadingEdgeLength(dp(28));
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(14), dp(10), dp(14), dp(44));
        content.setClipChildren(false);
        content.setClipToPadding(false);
        scroll.addView(content, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        right.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        rp.setMarginStart(dp(22));
        row.addView(right, rp);
        return root;
    }

    private View railItem(String key, int icon, int label) {
        LinearLayout item = new LinearLayout(this);
        item.setOrientation(LinearLayout.HORIZONTAL);
        item.setGravity(Gravity.CENTER_VERTICAL);
        item.setFocusable(true);
        item.setClickable(true);
        item.setMinimumHeight(dp(46));
        item.setPaddingRelative(dp(14), 0, dp(10), 0);
        item.setBackground(round(0, 23));
        ImageView glyph = new ImageView(this);
        glyph.setImageResource(icon);
        item.addView(glyph, new LinearLayout.LayoutParams(dp(21), dp(21)));
        TextView t = text(s(label), 17, TEXT_SOFT, false);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tp.setMarginStart(dp(13));
        item.addView(t, tp);
        item.setTag(new View[]{glyph, t});
        item.setOnFocusChangeListener((v, focused) -> {
            lift(v, focused, 1.04f);
            if (focused) {
                pending = key;
                main.removeCallbacks(showPending);
                main.postDelayed(showPending, category == null ? 0 : 120);
            }
            paintRail();
        });
        item.setOnClickListener(v -> enter());
        railItems.put(key, item);
        return item;
    }

    private void paintRail() {
        for (Map.Entry<String, View> e : railItems.entrySet()) {
            View item = e.getValue();
            boolean focused = item.isFocused();
            boolean selected = e.getKey().equals(category);
            ((GradientDrawable) item.getBackground()).setColor(focused ? CARD_FOCUSED : selected ? 0x2EFFFFFF : 0);
            int fg = focused ? DARK : selected ? TEXT : TEXT_SOFT;
            View[] parts = (View[]) item.getTag();
            ((ImageView) parts[0]).setImageTintList(ColorStateList.valueOf(fg));
            ((TextView) parts[1]).setTextColor(fg);
        }
    }

    private void focusRail() {
        View item = railItems.get(category);
        if (item != null) item.requestFocus();
    }

    /** Into the cards: the first one, with the page at its top. */
    private void enter() {
        if (pending != null && !pending.equals(category)) {
            main.removeCallbacks(showPending);
            show(pending);
        }
        if (pendingBuild != null) {
            content.animate().cancel();
            pendingBuild.run();
            content.setAlpha(1f);
            content.setTranslationY(0f);
        }
        ArrayList<View> focusables = new ArrayList<>();
        content.addFocusables(focusables, View.FOCUS_FORWARD);
        if (focusables.isEmpty()) return;
        scroll.scrollTo(0, 0);
        focusables.get(0).requestFocus();
    }

    // ---- pages ----

    private void show(String key) {
        main.removeCallbacks(showPending);
        pending = null;
        if (key.equals(category)) {
            paintRail();
            return;
        }
        category = key;
        paintRail();
        int i = index(key);
        title.setText(CATEGORY_LABELS[i]);
        note.setText(CATEGORY_NOTES[i]);
        pendingBuild = () -> {
            pendingBuild = null;
            build(key, null);
            scroll.scrollTo(0, 0);
        };
        content.animate().cancel();
        if (!motion || content.getChildCount() == 0) {
            pendingBuild.run();
            content.setAlpha(1f);
            content.setTranslationY(0f);
            return;
        }
        content.animate().alpha(0f).setDuration(90).withLayer().withEndAction(() -> {
            if (pendingBuild == null) return;   // already built: Right came first
            pendingBuild.run();
            content.setTranslationY(dp(14));
            content.animate().alpha(1f).translationY(0f).setDuration(220)
                    .setInterpolator(new DecelerateInterpolator(1.6f)).withLayer().start();
        }).start();
    }

    /** The same page again with fresh values, focus back on the card it was on. */
    private void rebuild() {
        View focus = getCurrentFocus();
        String key = null;
        boolean inContent = focus != null && inside(focus, content);
        if (inContent) {
            for (Map.Entry<String, View> e : cards.entrySet()) if (e.getValue() == focus) key = e.getKey();
            // Off the cards first: taking the focused one away would hand focus to the column's first item, whose
            // page would then replace this one.
            railItems.get(category).requestFocus();
        }
        int y = scroll.getScrollY();
        build(category, key);
        if (key == null) scroll.scrollTo(0, y);
    }

    private void build(String key, String focusKey) {
        content.removeAllViews();
        cards.clear();
        refreshers.clear();
        sliders.clear();
        switch (key) {
            case APPS: buildApps(); break;
            case PICTURE: buildPicture(); break;
            case NETWORK: buildNetwork(); break;
            case INPUTS: buildInputs(); break;
            case DEVICES: buildDevices(); break;
            case POWER: buildPower(); break;
            case SYSTEM: buildSystem(); break;
            default: buildAppearance(); break;
        }
        View focus = focusKey == null ? null : cards.get(focusKey);
        if (focus != null) focus.requestFocus();
    }

    private void buildAppearance() {
        List<HubPreviews.GlassChoice> materials = new ArrayList<>(), edges = new ArrayList<>();
        boolean liquid = config.liquidGlass;
        compare("material", R.string.hub_glass_material, R.string.hub_glass_material_note, MATERIALS, MATERIAL_LABELS,
                config.glassMaterial, i -> {
                    HubPreviews.GlassChoice c = new HubPreviews.GlassChoice(this, liquid, MATERIALS[i], config.glassEdge);
                    materials.add(c);
                    return c;
                }, value -> {
                    setGlass(value, config.glassEdge);
                    for (int i = 0; i < edges.size(); i++) edges.get(i).style(value, EDGES[i]);
                }, null);
        compare("edge", R.string.hub_glass_edge, R.string.hub_glass_edge_note, EDGES, EDGE_LABELS,
                config.glassEdge, i -> {
                    HubPreviews.GlassChoice c = new HubPreviews.GlassChoice(this, liquid, config.glassMaterial, EDGES[i]);
                    edges.add(c);
                    return c;
                }, value -> {
                    setGlass(config.glassMaterial, value);
                    for (int i = 0; i < materials.size(); i++) materials.get(i).style(MATERIALS[i], value);
                }, null);
        List<HubPreviews.MotionChoice> demos = new ArrayList<>();
        compare("focus", R.string.hub_focus_motion, R.string.hub_focus_motion_note, FOCUS, FOCUS_LABELS,
                config.focusStyle, i -> {
                    HubPreviews.MotionChoice c = new HubPreviews.MotionChoice(this, FOCUS[i]);
                    demos.add(c);
                    return c;
                }, value -> {
                    choices.edit().putString(Config.FOCUS_STYLE_KEY, value).apply();
                    if (!config.animations && !"glass".equals(value)) {
                        choices.edit().putBoolean("animations", true).apply();
                    }
                    changed();
                }, focused -> {
                    for (HubPreviews.MotionChoice d : demos) d.play(focused && motion);
                });

        section(R.string.hub_section_home);
        List<View> grid = new ArrayList<>();
        grid.add(card("wallpaper", R.drawable.ic_appearance, s(R.string.hub_wallpaper), s(R.string.hub_wallpaper_value),
                () -> center("wallpaper")));
        grid.add(cycle("clock", R.drawable.ic_timer, s(R.string.hub_clock), () -> clockLabel(config.clockFormat), () -> {
            choices.edit().putString(Config.CLOCK_FORMAT_KEY, next(CLOCKS, config.clockFormat)).apply();
            changed();
        }));
        grid.add(toggle("weather", R.drawable.ic_weather, s(R.string.hub_weather), () -> config.weather, on -> {
            choices.edit().putBoolean(Config.WEATHER_KEY, on).apply();
            changed();
        }));
        grid.add(toggle("status", R.drawable.ic_wifi, s(R.string.hub_status_line), () -> config.homeStatus, on -> {
            choices.edit().putBoolean(Config.HOME_STATUS_KEY, on).apply();
            changed();
        }));
        grid.add(cycle("columns", R.drawable.ic_apps, s(R.string.hub_columns), () -> String.valueOf(config.columns), () -> {
            choices.edit().putInt("columns", next(COLUMNS, config.columns)).apply();
            changed();
        }));
        grid.add(toggle("animations", R.drawable.glyph_player, s(R.string.hub_animations), () -> config.animations, on -> {
            choices.edit().putBoolean("animations", on).putBoolean("advanced_effects", on && config.advancedEffects).apply();
            changed();
            for (HubPreviews.MotionChoice d : demos) d.play(false);
        }));
        grid(grid);
    }

    private void buildApps() {
        List<View> grid = new ArrayList<>();
        grid.add(card("reorder", R.drawable.ic_swap_vert, s(R.string.hub_reorder), s(R.string.hub_reorder_value), () -> {
            setResult(RESULT_OK, new Intent().putExtra(LauncherSettingsActivity.EXTRA_REORDER, true));
            finish();
        }));
        addAndroid(grid, "manage", R.drawable.ic_apps, R.string.hub_manage_apps, s(R.string.hub_manage_apps_value),
                Settings.ACTION_MANAGE_APPLICATIONS_SETTINGS);
        if (NativeSettings.xiaomi(this)) {
            grid.add(live("storage", R.drawable.ic_system, s(R.string.hub_storage), this::storage,
                    () -> NativeSettings.send(this, "diskinfo"), true));
        }
        grid(grid);
    }

    /**
     * The picture mode, the picture values and the colour temperature are made here, through the calls Xiaomi's own
     * menus make (TvControls); the rarer ones (motion smoothing, noise reduction, the expert settings) open Xiaomi's
     * panels over this page.
     */
    private void buildPicture() {
        boolean xiaomi = NativeSettings.xiaomi(this);
        boolean middleware = TvControls.picture() != null;
        if (PictureModes.available(this)) {
            chips("mode", R.string.hub_picture_mode, R.string.hub_picture_mode_note, PictureModes.offered(),
                    m -> PictureModes.name(this, m), PictureModes::current, m -> PictureModes.set(this, m),
                    () -> {   // every mode keeps its own values: show the new mode's
                        for (Slider s : sliders) s.read();
                    });
        }
        if (middleware) {
            levels();
            int[] temps = colorTemps();
            if (temps.length > 1) {
                chips("temp", R.string.hub_color_temp, R.string.hub_color_temp_note, temps,
                        t -> TvControls.tempName(this, t), TvControls::colorTemp, TvControls::setColorTemp, null);
            }
        }
        if (xiaomi) {
            section(R.string.hub_section_picture_more);
            List<View> grid = new ArrayList<>();
            if (middleware && TvControls.eyeProtection() != null) {
                grid.add(toggle("eye", R.drawable.ic_eye, s(R.string.hub_eye), () -> {
                    Boolean on = TvControls.eyeProtection();
                    return on != null && on;
                }, on -> TvControls.setEyeProtection(this, on)));
            }
            grid.add(nativeCard("menu", R.drawable.ic_picture_mode, s(R.string.hub_picture_menu),
                    s(R.string.hub_picture_menu_value), () -> NativeSettings.send(this, "DISPLAY_SETTINGS_POPUP")));
            grid.add(nativeCard("advanced", R.drawable.glyph_tvsettings, s(R.string.hub_picture_advanced),
                    s(R.string.hub_picture_advanced_value), () -> NativeSettings.send(this, "display.advanced")));
            grid.add(nativeCard("expert", R.drawable.glyph_tvsettings, s(R.string.hub_picture_expert),
                    s(R.string.hub_picture_expert_value), () -> NativeSettings.send(this, "display.expert")));
            grid.add(nativeCard("picture_page", R.drawable.ic_picture, s(R.string.hub_picture_page),
                    s(R.string.hub_picture_page_value), () -> NativeSettings.send(this, "display_settings")));
            grid(grid);
            section(R.string.hub_section_sound);
            List<View> sound = new ArrayList<>();
            if (TvControls.canWriteSettings(this)) {
                sound.add(toggle("key_tones", R.drawable.ic_speaker, s(R.string.hub_key_tones),
                        () -> TvControls.keyTones(this), on -> TvControls.setKeyTones(this, on)));
            }
            sound.add(nativeCard("effects", R.drawable.glyph_voice, s(R.string.hub_sound_effect),
                    s(R.string.hub_sound_effect_value), () -> NativeSettings.send(this, "SOUND_EFFECT_POPUP")));
            sound.add(nativeCard("sound_page", R.drawable.ic_speaker, s(R.string.hub_sound_page),
                    s(R.string.hub_sound_page_value), () -> NativeSettings.send(this, "sound_settings")));
            grid(sound);
        } else {
            List<View> grid = new ArrayList<>();
            grid.add(nativeCard("display", R.drawable.ic_picture, s(R.string.hub_picture_page), "",
                    () -> open(SystemSettings.displayIntent(this))));
            addAndroid(grid, "sound", R.drawable.ic_speaker, R.string.hub_sound_page, "", Settings.ACTION_SOUND_SETTINGS);
            grid(grid);
        }
    }

    /** The colour temperatures to offer: the TV's list, without Custom unless it is the one in use (Custom is edited
     *  in Xiaomi's white balance, so picking it here would only pick values set there). */
    private int[] colorTemps() {
        int[] all = TvControls.colorTemps();
        int now = TvControls.colorTemp();
        int n = 0;
        int[] out = new int[all.length];
        for (int t : all) if (t != TvControls.TEMP_CUSTOM || t == now) out[n++] = t;
        return java.util.Arrays.copyOf(out, n);
    }

    private void buildNetwork() {
        networkCard();
        List<View> grid = new ArrayList<>();
        if (!addXiaomi(grid, "wifi", R.drawable.ic_wifi, R.string.hub_wifi_settings, s(R.string.hub_wifi_settings_value),
                "WIFI_SETTINGS")) {
            addAndroid(grid, "wifi", R.drawable.ic_wifi, R.string.hub_wifi_settings, s(R.string.hub_wifi_settings_value),
                    Settings.ACTION_WIFI_SETTINGS);
        }
        addXiaomi(grid, "speed", R.drawable.ic_timer, R.string.hub_speed_test, s(R.string.hub_speed_test_value),
                "NETWORK_SPEED_TEST");
        addXiaomi(grid, "diagnose", R.drawable.ic_diagnose, R.string.hub_diagnose, s(R.string.hub_diagnose_value),
                "action.NETWORK_DIAGNOSE");
        if (NativeSettings.xiaomi(this)) {
            grid.add(nativeCard("network_page", R.drawable.ic_ethernet, s(R.string.hub_network_page),
                    s(R.string.hub_network_page_value), () -> NativeSettings.send(this, "connect_settings")));
        }
        grid(grid);
    }

    private void buildInputs() {
        List<View> ports = new ArrayList<>();
        for (SettingsCenterActivity.Port p : SettingsCenterActivity.ports(this, config)) {
            if (InputPrefs.hidden(this, p.id)) continue;
            String own = InputPrefs.label(this, p.id);
            String name = own != null ? own : p.systemName != null ? p.systemName : p.label;
            String state = stateLabel(p.state);
            String value = name.equals(p.label) ? state : state.isEmpty() ? p.label : state + " · " + p.label;
            ports.add(card("input:" + p.id, p.hdmi ? R.drawable.ic_input : R.drawable.ic_av, name, value, () -> {
                setResult(RESULT_OK, new Intent().putExtra(SettingsCenterActivity.EXTRA_OPEN_INPUT, p.switchId));
                finish();
            }));
        }
        grid(ports);
        if (!ports.isEmpty()) section(R.string.hub_section_more);
        List<View> grid = new ArrayList<>();
        if (ports.isEmpty() && NativeSettings.xiaomi(this)) {
            // No ports to list here: the TV's own source list instead.
            grid.add(nativeCard("input_menu", R.drawable.ic_input, s(R.string.hub_input_switch),
                    s(R.string.hub_input_switch_value), () -> NativeSettings.send(this, "INPUTSOURCE_POPUP")));
        }
        if (!ports.isEmpty()) {
            grid.add(card("input_names", R.drawable.ic_rename, s(R.string.hub_input_manage),
                    s(R.string.hub_input_manage_value), () -> center("inputs")));
        }
        grid(grid);
    }

    private void buildDevices() {
        List<View> grid = new ArrayList<>();
        if (NativeSettings.xiaomi(this)) {
            grid.add(nativeCard("bluetooth", R.drawable.ic_remote, s(R.string.hub_bluetooth),
                    s(R.string.hub_bluetooth_value), () -> NativeSettings.send(this, "bluetooth_settings")));
        } else {
            addAndroid(grid, "bluetooth", R.drawable.ic_remote, R.string.hub_bluetooth, s(R.string.hub_bluetooth_value),
                    Settings.ACTION_BLUETOOTH_SETTINGS);
        }
        addXiaomi(grid, "remote", R.drawable.ic_remote, R.string.hub_add_remote, s(R.string.hub_add_remote_value),
                "ADD_REMOTE");
        grid(grid);
    }

    private void buildPower() {
        List<View> grid = new ArrayList<>();
        grid.add(cycle("saver", R.drawable.ic_screensaver, s(R.string.hub_saver_kind),
                () -> s(Aerials.CLOCK.equals(Aerials.kind(this)) ? R.string.hub_saver_clock : R.string.hub_saver_aerial),
                () -> {
                    String kind = Aerials.CLOCK.equals(Aerials.kind(this)) ? Aerials.AERIAL : Aerials.CLOCK;
                    choices.edit().putString(Config.SCREENSAVER_KEY, kind).apply();
                    changed();
                }));
        grid.add(live("videos", R.drawable.ic_play_button, s(R.string.import_videos_title), this::videoCount,
                () -> center(SettingsCenterActivity.PAGE_IMPORT_VIDEOS), false));
        grid.add(cycle("idle", R.drawable.ic_timer, s(R.string.hub_idle), () -> idleLabel(config.homeIdleClockMinutes),
                () -> {
                    choices.edit().putInt(Config.IDLE_CLOCK_KEY, next(IDLE_MINUTES, config.homeIdleClockMinutes)).apply();
                    changed();
                }));
        grid.add(card("preview", R.drawable.glyph_player, s(R.string.hub_saver_preview),
                s(R.string.hub_saver_preview_value), () -> open(Aerials.screensaver(this))));
        grid.add(cycle("sleep", R.drawable.ic_power, s(R.string.hub_sleep), this::sleepLabel, () -> {
            int[] steps = new int[SleepTimer.MINUTES.length + 1];
            System.arraycopy(SleepTimer.MINUTES, 0, steps, 1, SleepTimer.MINUTES.length);
            int chosen = SleepTimer.remainingMs(this) > 0 ? SleepTimer.chosenMinutes(this) : 0;
            int minutes = next(steps, chosen);
            if (minutes == 0) SleepTimer.cancel(this);
            else SleepTimer.set(this, minutes);
        }));
        if (NativeSettings.xiaomi(this)) {
            grid.add(nativeCard("general", R.drawable.ic_power, s(R.string.hub_general), s(R.string.hub_general_value),
                    () -> NativeSettings.send(this, "general_settings")));
        }
        grid(grid);
    }

    private void buildSystem() {
        boolean write = TvControls.canWriteSettings(this);
        if (write) {
            // Made here, through the settings keys the TV's own switches write (TvControls).
            List<View> direct = new ArrayList<>();
            direct.add(toggle("time24", R.drawable.ic_timer, s(R.string.hub_time24), () -> TvControls.time24(this),
                    on -> TvControls.setTime24(this, on)));
            direct.add(toggle("auto_time", R.drawable.ic_language, s(R.string.hub_auto_time),
                    () -> TvControls.global(this, Settings.Global.AUTO_TIME, 1),
                    on -> TvControls.setGlobal(this, Settings.Global.AUTO_TIME, on)));
            grid(direct);
            section(R.string.hub_section_security);
            List<View> security = new ArrayList<>();
            security.add(toggle("adb", R.drawable.ic_developer, s(R.string.hub_adb),
                    () -> TvControls.global(this, Settings.Global.ADB_ENABLED, 0),
                    on -> TvControls.setGlobal(this, Settings.Global.ADB_ENABLED, on)));
            security.add(toggle("unknown_sources", R.drawable.ic_lock_open, s(R.string.hub_unknown_sources),
                    () -> TvControls.global(this, "install_non_market_apps", 0),
                    on -> TvControls.setGlobal(this, "install_non_market_apps", on)));
            grid(security);
            section(R.string.hub_section_more);
        }
        List<View> grid = new ArrayList<>();
        grid.add(card("about", R.drawable.ic_system, s(R.string.hub_about),
                getString(R.string.hub_about_value, Build.MODEL, Build.VERSION.RELEASE), () -> center("about")));
        Locale locale = getResources().getConfiguration().getLocales().get(0);
        addAndroid(grid, "language", R.drawable.ic_language, R.string.hub_language, locale.getDisplayName(locale),
                Settings.ACTION_LOCALE_SETTINGS);
        addAndroid(grid, "date", R.drawable.ic_timer, R.string.hub_date,
                s(write ? R.string.hub_date_value_rest : R.string.hub_date_value), Settings.ACTION_DATE_SETTINGS);
        addAndroid(grid, "keyboard", R.drawable.ic_keyboard, R.string.hub_keyboard, s(R.string.hub_keyboard_value),
                Settings.ACTION_INPUT_METHOD_SETTINGS);
        addAndroid(grid, "accessibility", R.drawable.ic_accessibility, R.string.hub_accessibility,
                s(R.string.hub_accessibility_value), Settings.ACTION_ACCESSIBILITY_SETTINGS);
        if (NativeSettings.xiaomi(this)) {
            grid.add(nativeCard("security", R.drawable.ic_lock, s(R.string.hub_security),
                    s(write ? R.string.hub_security_value_rest : R.string.hub_security_value),
                    () -> NativeSettings.send(this, "security_settings")));
        }
        addAndroid(grid, "developer", R.drawable.ic_developer, R.string.hub_developer, s(R.string.hub_developer_value),
                Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS);
        grid.add(card("launcher", R.drawable.ic_home_settings, s(R.string.hub_launcher_advanced),
                s(R.string.hub_launcher_advanced_value),
                () -> startActivityForResult(new Intent(this, LauncherSettingsActivity.class), ADVANCED_REQUEST)));
        if (HomeKeyService.canOpenPowerMenu()) {
            grid.add(nativeCard("power", R.drawable.ic_power, s(R.string.hub_power_menu), s(R.string.hub_power_menu_value),
                    HomeKeyService::openPowerMenu));
        }
        grid(grid);
        section(R.string.hub_section_full);
        List<View> full = new ArrayList<>();
        Intent vendor = SystemSettings.vendorIntent(this);
        if (vendor != null && vendor.getComponent() != null
                && vendor.getComponent().getPackageName().startsWith("com.xiaomi")) {
            full.add(nativeCard("xiaomi", R.drawable.ic_settings, s(R.string.hub_full_xiaomi), s(R.string.hub_full_value),
                    () -> open(vendor)));
        }
        Intent aosp = NativeSettings.android(this, Settings.ACTION_SETTINGS);
        if (aosp != null) {
            full.add(nativeCard("android", R.drawable.glyph_tvsettings, s(R.string.hub_full_android), s(R.string.hub_full_value),
                    () -> open(aosp)));
        }
        grid(full);
    }

    // ---- the comparisons ----

    private interface Preview {
        View make(int i);
    }

    private interface Pick {
        void pick(String value);
    }

    private interface Focus {
        void changed(boolean focused);
    }

    /**
     * A row of choices side by side, each drawn as it would look, with the one in use ticked; OK takes the focused
     * one. onFocus hears whether any of them has focus (the motion pictures run only then).
     */
    private void compare(String key, int titleRes, int noteRes, String[] values, int[] labels, String current,
                         Preview preview, Pick pick, Focus onFocus) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(16), dp(20), dp(18));
        box.setClipChildren(false);
        box.setClipToPadding(false);
        box.setBackground(round(0x14FFFFFF, 24));
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(text(s(titleRes), 18, TEXT, true));
        TextView now = text("", 14.5f, TEXT_DIM, false);
        now.setGravity(Gravity.END);
        head.addView(now, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        box.addView(head);
        TextView n = text(s(noteRes), 13.5f, TEXT_DIM, false);
        n.setPadding(0, dp(5), 0, 0);
        box.addView(n);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setClipChildren(false);
        row.setClipToPadding(false);
        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        rowLp.topMargin = dp(14);
        box.addView(row, rowLp);

        List<View> options = new ArrayList<>();
        List<View> marks = new ArrayList<>();
        List<TextView> captions = new ArrayList<>();
        String[] chosen = {current};
        Runnable mark = () -> {
            for (int i = 0; i < values.length; i++) {
                boolean on = values[i].equals(chosen[0]);
                marks.get(i).setVisibility(on ? View.VISIBLE : View.GONE);
                if (!options.get(i).isFocused()) captions.get(i).setTextColor(on ? TEXT : TEXT_DIM);
                if (on) now.setText(getString(R.string.hub_current, s(labels[i])));
            }
        };
        for (int i = 0; i < values.length; i++) {
            final int index = i;
            LinearLayout option = new LinearLayout(this);
            option.setOrientation(LinearLayout.VERTICAL);
            option.setGravity(Gravity.CENTER_HORIZONTAL);
            option.setFocusable(true);
            option.setClickable(true);
            option.setClipChildren(false);
            FrameLayout frame = new FrameLayout(this);
            View picture = preview.make(i);
            frame.addView(picture, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT));
            rounded(frame, 16);
            GradientDrawable ring = new GradientDrawable();
            ring.setCornerRadius(dp(16));
            ring.setColor(0);
            ring.setStroke(dp(1), 0x26FFFFFF);
            frame.setForeground(ring);
            ImageView tick = new ImageView(this);
            tick.setImageResource(R.drawable.ic_check);
            tick.setImageTintList(ColorStateList.valueOf(DARK));
            tick.setBackground(oval(0xF2FFFFFF));
            tick.setPadding(dp(3), dp(3), dp(3), dp(3));
            FrameLayout.LayoutParams tl = new FrameLayout.LayoutParams(dp(22), dp(22), Gravity.TOP | Gravity.END);
            tl.setMargins(0, dp(7), dp(7), 0);
            frame.addView(tick, tl);
            marks.add(tick);
            option.addView(frame, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(90)));
            TextView caption = text(s(labels[i]), 15, TEXT_DIM, false);
            caption.setGravity(Gravity.CENTER);
            caption.setPadding(0, dp(9), 0, 0);
            option.addView(caption, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
            captions.add(caption);
            option.setOnFocusChangeListener((v, focused) -> {
                ring.setStroke(focused ? dp(3) : dp(1), focused ? 0xFFFFFFFF : 0x26FFFFFF);
                caption.setTextColor(focused || values[index].equals(chosen[0]) ? TEXT : TEXT_DIM);
                caption.setTypeface(font(focused));
                lift(v, focused, 1.06f);
                if (onFocus != null) main.post(() -> {
                    boolean any = false;
                    for (View o : options) any |= o.isFocused();
                    onFocus.changed(any);
                });
            });
            option.setOnClickListener(v -> {
                if (values[index].equals(chosen[0])) return;
                chosen[0] = values[index];
                pick.pick(values[index]);
                mark.run();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) lp.setMarginStart(dp(14));
            row.addView(option, lp);
            options.add(option);
            cards.put(key + ":" + values[i], option);
        }
        mark.run();
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(content.getChildCount() == 0 ? 4 : 16);
        content.addView(box, lp);
    }

    private interface IntName {
        String name(int value);
    }

    private interface IntGet {
        int get();
    }

    private interface IntSet {
        void set(int value);
    }

    /**
     * A TV setting with a few named values as chips, five to a line: OK switches it on the TV at once and the tick
     * follows what the TV reports (read again shortly after, since the TV switches in its own time, and whenever
     * this window has focus back). after runs once the TV has had that time.
     */
    private void chips(String key, int titleRes, int noteRes, int[] values, IntName name, IntGet current, IntSet set,
                       Runnable after) {
        LinearLayout box = box(titleRes, noteRes);
        LinearLayout line = null;
        List<View> chips = new ArrayList<>();
        int[] now = {current.get()};
        Runnable paint = () -> {
            for (View c : chips) {
                boolean on = (Integer) c.getTag() == now[0];
                ((View[]) c.getTag(R.id.hub_parts))[0].setVisibility(on ? View.VISIBLE : View.GONE);
            }
        };
        Runnable read = () -> {
            int v = current.get();
            if (v >= 0) {
                now[0] = v;
                paint.run();
            }
        };
        for (int i = 0; i < values.length; i++) {
            if (i % 5 == 0) {
                line = new LinearLayout(this);
                line.setOrientation(LinearLayout.HORIZONTAL);
                line.setClipChildren(false);
                LinearLayout.LayoutParams ll = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT);
                ll.topMargin = dp(i == 0 ? 14 : 12);
                box.addView(line, ll);
            }
            int value = values[i];
            LinearLayout chip = new LinearLayout(this);
            chip.setOrientation(LinearLayout.HORIZONTAL);
            chip.setGravity(Gravity.CENTER);
            chip.setFocusable(true);
            chip.setClickable(true);
            chip.setMinimumHeight(dp(48));
            chip.setPadding(dp(12), 0, dp(12), 0);
            GradientDrawable bg = round(CARD, 24);
            chip.setBackground(bg);
            ImageView tick = new ImageView(this);
            tick.setImageResource(R.drawable.ic_check);
            tick.setImageTintList(ColorStateList.valueOf(TEXT));
            LinearLayout.LayoutParams kp = new LinearLayout.LayoutParams(dp(18), dp(18));
            kp.setMarginEnd(dp(6));
            chip.addView(tick, kp);
            TextView label = text(name.name(value), 16, TEXT, false);
            label.setSingleLine(true);
            label.setEllipsize(TextUtils.TruncateAt.END);
            chip.addView(label);
            chip.setTag(value);
            chip.setTag(R.id.hub_parts, new View[]{tick});
            chip.setOnFocusChangeListener((v, focused) -> {
                bg.setColor(focused ? CARD_FOCUSED : CARD);
                label.setTextColor(focused ? DARK : TEXT);
                tick.setImageTintList(ColorStateList.valueOf(focused ? DARK : TEXT));
                lift(v, focused, 1.06f);
            });
            chip.setOnClickListener(v -> {
                set.set(value);
                now[0] = value;
                paint.run();
                main.postDelayed(() -> {
                    read.run();
                    if (after != null) after.run();
                }, 900);
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i % 5 > 0) lp.setMarginStart(dp(10));
            line.addView(chip, lp);
            chips.add(chip);
            cards.put(key + ":" + value, chip);
        }
        if (values.length % 5 != 0 && line != null) {   // keep the last line's chips the width of the others
            for (int i = values.length % 5; i < 5; i++) {
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, 1, 1f);
                lp.setMarginStart(dp(10));
                line.addView(new View(this), lp);
            }
        }
        paint.run();
        refreshers.add(read);
        addBox(box);
    }

    /** A titled group on the page, as the comparisons and the chips have. */
    private LinearLayout box(int titleRes, int noteRes) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(16), dp(20), dp(18));
        box.setClipChildren(false);
        box.setClipToPadding(false);
        box.setBackground(round(0x14FFFFFF, 24));
        box.addView(text(s(titleRes), 18, TEXT, true));
        TextView n = text(s(noteRes), 13.5f, TEXT_DIM, false);
        n.setPadding(0, dp(5), 0, 0);
        box.addView(n);
        return box;
    }

    private void addBox(View box) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(content.getChildCount() == 0 ? 4 : 16);
        content.addView(box, lp);
    }

    // ---- picture values ----

    /** The sliders on the page, read again when the picture mode changes (each mode keeps its own values). */
    private final List<Slider> sliders = new ArrayList<>();

    /** Backlight, brightness, contrast, saturation and sharpness as sliders: Left and Right set them at once. */
    private void levels() {
        LinearLayout box = box(R.string.hub_levels, R.string.hub_levels_note);
        boolean first = true;
        for (TvControls.Level level : TvControls.LEVELS) {
            int value = TvControls.get(level);
            if (value < 0) continue;   // the TV will not say: leave it to its own menu
            Slider slider = new Slider(level, value);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.topMargin = dp(first ? 14 : 10);
            first = false;
            box.addView(slider.row, lp);
            sliders.add(slider);
            refreshers.add(slider::read);
        }
        if (!first) addBox(box);
    }

    /**
     * One picture value: its name, a bar and the number. Left and Right step it on the TV as they go, faster while
     * held; the number is the TV's own (the backlight in its own range, as Xiaomi's menu shows it).
     */
    private final class Slider {
        final TvControls.Level level;
        final int min, max;
        int value;
        final LinearLayout row;
        final TextView name, number;
        final Track track;
        private final Runnable readBack = this::read;

        Slider(TvControls.Level level, int start) {
            this.level = level;
            int[] range = TvControls.range(level);
            min = range[0];
            max = range[1];
            value = clamp(start);
            row = new LinearLayout(SettingsHubActivity.this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setFocusable(true);
            row.setClickable(true);
            row.setMinimumHeight(dp(50));
            row.setPaddingRelative(dp(20), 0, dp(20), 0);
            GradientDrawable bg = round(CARD, 25);
            row.setBackground(bg);
            name = text(s(level.label), 16.5f, TEXT, false);
            name.setSingleLine(true);
            row.addView(name, new LinearLayout.LayoutParams(dp(92), ViewGroup.LayoutParams.WRAP_CONTENT));
            track = new Track(SettingsHubActivity.this, density);
            LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(0, dp(22), 1f);
            tp.setMarginStart(dp(8));
            tp.setMarginEnd(dp(16));
            row.addView(track, tp);
            number = text("", 16.5f, TEXT, true);
            number.setGravity(Gravity.END);
            number.setFontFeatureSettings("tnum");
            row.addView(number, new LinearLayout.LayoutParams(dp(40), ViewGroup.LayoutParams.WRAP_CONTENT));
            row.setTag(R.id.hub_slider, this);
            row.setOnFocusChangeListener((v, focused) -> {
                bg.setColor(focused ? CARD_FOCUSED : CARD);
                name.setTextColor(focused ? DARK : TEXT);
                number.setTextColor(focused ? DARK : TEXT);
                track.focused = focused;
                track.invalidate();
                lift(v, focused, 1.02f);
            });
            cards.put("level:" + level.key, row);
            paint();
        }

        private int clamp(int v) {
            return Math.max(min, Math.min(max, v));
        }

        void paint() {
            number.setText(String.valueOf(value));
            track.fraction = (value - min) / (float) Math.max(1, max - min);
            track.invalidate();
        }

        /** One step per press; held, the steps grow so a whole range takes a few seconds. */
        void nudge(int dir, int repeat) {
            int step = repeat < 4 ? 1 : repeat < 12 ? 2 : 5;
            int v = clamp(value + dir * step);
            if (v == value) return;
            value = v;
            paint();
            TvControls.set(level, v);
            main.removeCallbacks(readBack);
        }

        /** The key is up: show what the TV took, once it has. */
        void settle() {
            main.removeCallbacks(readBack);
            main.postDelayed(readBack, 600);
        }

        void read() {
            int v = TvControls.get(level);
            if (v < 0 || v == value) return;
            value = clamp(v);
            paint();
        }
    }

    /** A slider's bar: the part up to the value filled, a knob at its end. */
    private static final class Track extends View {
        float fraction;
        boolean focused;
        private final float dp;
        private final android.graphics.Paint paint = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);

        Track(Context ctx, float dp) {
            super(ctx);
            this.dp = dp;
            paint.setStrokeCap(android.graphics.Paint.Cap.ROUND);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        }

        @Override
        protected void onDraw(android.graphics.Canvas canvas) {
            float knob = (focused ? 8 : 6) * dp, cy = getHeight() / 2f;
            float left = knob, right = getWidth() - knob;
            float x = left + (right - left) * Math.max(0f, Math.min(1f, fraction));
            paint.setStrokeWidth(5 * dp);
            paint.setColor(focused ? 0x2E000000 : 0x38FFFFFF);
            canvas.drawLine(left, cy, right, cy, paint);
            paint.setColor(focused ? DARK : 0xE6FFFFFF);
            canvas.drawLine(left, cy, x, cy, paint);
            paint.setStyle(android.graphics.Paint.Style.FILL);
            canvas.drawCircle(x, cy, knob, paint);
        }
    }

    /** The connection as the TV sees it, in a wide card; OK opens the TV's own network details. */
    private void networkCard() {
        HomeStatus.Snapshot snap = HomeStatus.read(this, config);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(22), dp(18), dp(22), dp(18));
        box.setBackground(round(CARD, 22));
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        ImageView glyph = new ImageView(this);
        glyph.setImageResource(snap.ethernet ? R.drawable.ic_ethernet : R.drawable.ic_wifi);
        FrameLayout disc = new FrameLayout(this);
        disc.setBackground(oval(DISC));
        disc.addView(glyph, new FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER));
        head.addView(disc, new LinearLayout.LayoutParams(dp(42), dp(42)));
        String kind = s(!snap.online ? R.string.hub_network_offline
                : snap.ethernet ? R.string.hub_network_wired : R.string.hub_network_wifi);
        TextView name = text(kind, 19, TEXT, true);
        LinearLayout.LayoutParams np = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        np.setMarginStart(dp(14));
        head.addView(name, np);
        TextView state = text(s(!snap.online ? R.string.hub_network_offline
                : snap.validated ? R.string.hub_network_online : R.string.hub_network_no_internet), 15,
                snap.online && snap.validated ? ON : 0xFFFF9F0A, true);
        head.addView(state);
        box.addView(head);

        List<String[]> facts = new ArrayList<>();
        if (snap.wifi) {
            int bars = snap.bars;
            String quality = s(bars >= 3 ? R.string.hub_signal_strong : bars == 2 ? R.string.hub_signal_good
                    : R.string.hub_signal_weak);
            facts.add(new String[]{s(R.string.hub_fact_signal), quality + " · " + snap.rssi + " dBm"});
            String band = HomeStatus.band(snap.frequencyMhz);
            int channel = HomeStatus.channel(snap.frequencyMhz);
            if (band != null) facts.add(new String[]{s(R.string.hub_fact_band),
                    channel > 0 ? band + " · " + getString(R.string.status_channel, channel) : band});
            String standard = HomeStatus.standard(snap.standard);
            if (standard != null) facts.add(new String[]{s(R.string.hub_fact_standard), standard});
            if (snap.linkMbps > 0) facts.add(new String[]{s(R.string.hub_fact_speed), snap.linkMbps + " Mbps"});
        }
        if (snap.ip != null) facts.add(new String[]{s(R.string.hub_fact_ip), snap.ip});
        if (snap.gateway != null) facts.add(new String[]{s(R.string.hub_fact_gateway), snap.gateway});
        if (snap.dns != null) facts.add(new String[]{s(R.string.hub_fact_dns), snap.dns});
        LinearLayout line = null;
        for (int i = 0; i < facts.size(); i++) {
            if (i % 3 == 0) {
                line = new LinearLayout(this);
                line.setOrientation(LinearLayout.HORIZONTAL);
                LinearLayout.LayoutParams ll = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT);
                ll.topMargin = dp(i == 0 ? 16 : 12);
                box.addView(line, ll);
            }
            LinearLayout cell = new LinearLayout(this);
            cell.setOrientation(LinearLayout.VERTICAL);
            TextView l = text(facts.get(i)[0], 13, TEXT_DIM, false);
            TextView v = text(facts.get(i)[1], 17, TEXT, false);
            v.setPadding(0, dp(4), 0, 0);
            v.setSingleLine(true);
            v.setEllipsize(TextUtils.TruncateAt.END);
            cell.addView(l);
            cell.addView(v);
            line.addView(cell, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }
        if (facts.size() % 3 != 0 && line != null) {
            line.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 3 - facts.size() % 3));
        }
        glyph.setImageTintList(ColorStateList.valueOf(TEXT));
        cards.put("network_status", box);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(4);
        content.addView(box, lp);
    }

    // ---- cards ----

    private interface Value {
        String get();
    }

    private interface Toggle {
        void set(boolean on);
    }

    private interface State {
        boolean get();
    }

    /** A card that opens a page of this launcher: symbol, title, a line under it, and a chevron. */
    private View card(String key, int icon, String label, String value, Runnable click) {
        return cardView(key, icon, label, value, CHEVRON, click, null);
    }

    /** A card that opens the TV's own page or panel for what this page does not make itself: marked ↗. */
    private View nativeCard(String key, int icon, String label, String value, Runnable click) {
        return cardView(key, icon, label, value, OUT, click, null);
    }

    /**
     * A card whose line is read again when this window gets focus back (after the TV's own panel closes); native
     * when OK opens the TV's own.
     */
    private View live(String key, int icon, String label, Value value, Runnable click, boolean outside) {
        View[] holder = new View[1];
        holder[0] = cardView(key, icon, label, value.get(), outside ? OUT : CHEVRON, click, null);
        TextView line = (TextView) ((View[]) holder[0].getTag(R.id.hub_parts))[1];
        refreshers.add(() -> line.setText(value.get()));
        return holder[0];
    }

    /** A card OK steps through: the value is the line, and changes in place. */
    private View cycle(String key, int icon, String label, Value value, Runnable step) {
        View[] holder = new View[1];
        holder[0] = cardView(key, icon, label, value.get(), "", null, null);
        TextView line = (TextView) ((View[]) holder[0].getTag(R.id.hub_parts))[1];
        holder[0].setOnClickListener(v -> {
            step.run();
            line.setText(value.get());
        });
        refreshers.add(() -> line.setText(value.get()));
        return holder[0];
    }

    /**
     * A card with a switch: OK turns it over. The switch then shows what state reads back (at once, again a moment
     * later for a TV that switches in its own time, and whenever this window has focus back), so a setting the TV
     * refused flips back rather than showing what it is not.
     */
    private View toggle(String key, int icon, String label, State state, Toggle set) {
        FrameLayout track = new FrameLayout(this);
        GradientDrawable trackBg = round(0x40FFFFFF, 13);
        track.setBackground(trackBg);
        View knob = new View(this);
        knob.setBackground(oval(0xFFFFFFFF));
        knob.setElevation(dp(1));
        FrameLayout.LayoutParams kp = new FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER_VERTICAL);
        kp.setMarginStart(dp(3));
        track.addView(knob, kp);
        boolean[] on = {state.get()};
        boolean[] focused = {false};
        Runnable paint = () -> {
            trackBg.setColor(on[0] ? ON : focused[0] ? 0x33000000 : 0x40FFFFFF);
            float x = on[0] ? dp(20) : 0f;
            if (motion && track.isAttachedToWindow()) knob.animate().translationX(x).setDuration(160).start();
            else knob.setTranslationX(x);
        };
        View card = cardView(key, icon, label, onOff(on[0]), null, null, track);
        TextView line = (TextView) ((View[]) card.getTag(R.id.hub_parts))[1];
        Runnable sync = () -> {
            boolean now = state.get();
            if (now == on[0]) return;
            on[0] = now;
            line.setText(onOff(now));
            paint.run();
        };
        card.setOnClickListener(v -> {
            on[0] = !on[0];
            line.setText(onOff(on[0]));
            paint.run();
            set.set(on[0]);
            main.removeCallbacks(sync);
            main.postDelayed(sync, 800);
        });
        refreshers.add(sync);
        card.setTag(R.id.hub_focus, (Focus) f -> {
            focused[0] = f;
            paint.run();
        });
        paint.run();
        return card;
    }

    private View cardView(String key, int icon, String label, String value, String chevron, Runnable click, View tail) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setFocusable(true);
        card.setClickable(true);
        card.setMinimumHeight(dp(78));
        card.setPaddingRelative(dp(16), dp(12), dp(16), dp(12));
        GradientDrawable bg = round(CARD, 20);
        card.setBackground(bg);
        FrameLayout disc = new FrameLayout(this);
        GradientDrawable discBg = oval(DISC);
        disc.setBackground(discBg);
        ImageView glyph = new ImageView(this);
        glyph.setImageResource(icon);
        glyph.setImageTintList(ColorStateList.valueOf(TEXT));
        disc.addView(glyph, new FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER));
        card.addView(disc, new LinearLayout.LayoutParams(dp(42), dp(42)));
        LinearLayout words = new LinearLayout(this);
        words.setOrientation(LinearLayout.VERTICAL);
        TextView t = text(label, 17.5f, TEXT, true);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        words.addView(t);
        TextView v = text(value == null ? "" : value, 14, TEXT_DIM, false);
        v.setSingleLine(true);
        v.setEllipsize(TextUtils.TruncateAt.END);
        v.setPadding(0, dp(5), 0, 0);
        words.addView(v);
        LinearLayout.LayoutParams wp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        wp.setMarginStart(dp(14));
        wp.setMarginEnd(dp(8));
        card.addView(words, wp);
        TextView arrow = null;
        if (tail != null) {
            card.addView(tail, new LinearLayout.LayoutParams(dp(46), dp(26)));
        } else if (OUT.equals(chevron)) {
            // Out to the TV's own settings: a small arrow up and out, as a link that leaves the page.
            arrow = text(chevron, 17, TEXT_DIM, false);
            arrow.setPadding(0, 0, dp(2), dp(1));
            card.addView(arrow);
        } else if (chevron != null && !chevron.isEmpty()) {
            arrow = text(chevron, 26, TEXT_DIM, false);
            arrow.setPadding(0, 0, 0, dp(3));
            card.addView(arrow);
        }
        TextView chev = arrow;
        card.setTag(R.id.hub_parts, new View[]{t, v});
        card.setOnFocusChangeListener((view, focused) -> {
            bg.setColor(focused ? CARD_FOCUSED : CARD);
            discBg.setColor(focused ? DISC_FOCUSED : DISC);
            glyph.setImageTintList(ColorStateList.valueOf(focused ? DARK : TEXT));
            t.setTextColor(focused ? DARK : TEXT);
            v.setTextColor(focused ? DARK_DIM : TEXT_DIM);
            if (chev != null) chev.setTextColor(focused ? DARK_DIM : TEXT_DIM);
            Object hook = view.getTag(R.id.hub_focus);
            if (hook instanceof Focus) ((Focus) hook).changed(focused);
            lift(view, focused, 1.035f);
        });
        if (click != null) card.setOnClickListener(x -> click.run());
        cards.put(key, card);
        return card;
    }

    /** A card for an activity of Xiaomi's settings app, if it is here; true when one was added. */
    private boolean addXiaomi(List<View> grid, String key, int icon, int label, String value, String action) {
        Intent intent = NativeSettings.xiaomiPage(this, action);
        if (intent == null) return false;
        grid.add(nativeCard(key, icon, s(label), value, () -> open(intent)));
        return true;
    }

    /** A card for an Android settings page, if it is here. */
    private void addAndroid(List<View> grid, String key, int icon, int label, String value, String action) {
        Intent intent = NativeSettings.android(this, action);
        if (intent != null) grid.add(nativeCard(key, icon, s(label), value, () -> open(intent)));
    }

    /** Cards two to a row, as tall as the taller of the two. */
    private void grid(List<View> list) {
        for (int i = 0; i < list.size(); i += 2) {
            LinearLayout line = new LinearLayout(this);
            line.setOrientation(LinearLayout.HORIZONTAL);
            line.setClipChildren(false);
            line.setClipToPadding(false);
            line.addView(list.get(i), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
            LinearLayout.LayoutParams second = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
            second.setMarginStart(dp(16));
            line.addView(i + 1 < list.size() ? list.get(i + 1) : new View(this), second);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.topMargin = dp(content.getChildCount() == 0 ? 4 : 14);
            content.addView(line, lp);
        }
    }

    private void section(int label) {
        TextView t = text(s(label), 15, TEXT_DIM, true);
        t.setPaddingRelative(dp(6), 0, 0, 0);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(26);
        lp.bottomMargin = dp(-2);
        content.addView(t, lp);
    }

    // ---- actions ----

    private void setGlass(String material, String edge) {
        choices.edit().putString(Config.GLASS_MATERIAL_KEY, material).putString(Config.GLASS_EDGE_KEY, edge).apply();
        changed();
        if (rail.getBackground() != null) rail.getBackground().invalidateSelf();   // the column's own glass too
    }

    /** Saved: Home rebuilds on its next resume because the change count moved (as SettingsCenterActivity does). */
    private void changed() {
        setResult(RESULT_OK);
        choices.edit().putLong(Config.SETTINGS_REVISION_KEY,
                choices.getLong(Config.SETTINGS_REVISION_KEY, 0) + 1).apply();
        config = Config.load(this);
        motion = config.animations && !config.reducedMotion;
    }

    /** One of SettingsCenterActivity's own pages; Back there returns here. */
    private void center(String page) {
        startActivityForResult(new Intent(this, SettingsCenterActivity.class)
                .putExtra(SettingsCenterActivity.EXTRA_PAGE, page), CENTER_REQUEST);
    }

    private void open(Intent intent) {
        try {
            startActivity(intent);
        } catch (RuntimeException e) {   // ActivityNotFoundException, SecurityException
            Toast.makeText(this, R.string.not_available, Toast.LENGTH_SHORT).show();
        }
    }

    // ---- values ----

    private String storage() {
        try {
            StatFs fs = new StatFs(Environment.getDataDirectory().getPath());
            return getString(R.string.hub_storage_value, Formatter.formatShortFileSize(this, fs.getAvailableBytes()),
                    Formatter.formatShortFileSize(this, fs.getTotalBytes()));
        } catch (RuntimeException e) {
            return "";
        }
    }

    private String clockLabel(String format) {
        return s("12".equals(format) ? R.string.hub_clock_12 : "24".equals(format) ? R.string.hub_clock_24
                : R.string.hub_clock_system);
    }

    private String idleLabel(int minutes) {
        return minutes <= 0 ? s(R.string.hub_idle_never) : getString(R.string.hub_minutes, minutes);
    }

    /** How many videos the screen saver has; its page adds them from the TV's storage. */
    private String videoCount() {
        int n = Aerials.clips(this).size();
        return n > 0 ? getResources().getQuantityString(R.plurals.center_saver_aerial_count, n, n)
                : s(R.string.import_videos_none);
    }

    private String sleepLabel() {
        if (SleepTimer.remainingMs(this) <= 0) return s(R.string.off);
        return getString(R.string.hub_sleep_left, Math.max(1, SleepTimer.remainingMinutes(this)));
    }

    private String stateLabel(int state) {
        switch (state) {
            case TvInputManager.INPUT_STATE_CONNECTED: return s(R.string.center_input_connected);
            case TvInputManager.INPUT_STATE_CONNECTED_STANDBY: return s(R.string.center_input_standby);
            case TvInputManager.INPUT_STATE_DISCONNECTED: return s(R.string.center_input_disconnected);
            default: return "";
        }
    }

    private String onOff(boolean on) {
        return s(on ? R.string.on : R.string.off);
    }

    private static String next(String[] values, String current) {
        for (int i = 0; i < values.length; i++) if (values[i].equals(current)) return values[(i + 1) % values.length];
        return values[0];
    }

    private static int next(int[] values, int current) {
        for (int i = 0; i < values.length; i++) if (values[i] == current) return values[(i + 1) % values.length];
        for (int v : values) if (v > current) return v;   // a theme's own value, such as 20: on to the next step
        return values[0];
    }

    private static int index(String key) {
        for (int i = 0; i < CATEGORIES.length; i++) if (CATEGORIES[i].equals(key)) return i;
        return 0;
    }

    // ---- views ----

    private static boolean inside(View v, View group) {
        for (View at = v; at != null; at = at.getParent() instanceof View ? (View) at.getParent() : null) {
            if (at == group) return true;
        }
        return false;
    }

    private void lift(View v, boolean on, float scale) {
        v.setElevation(on ? dp(12) : 0f);
        float s = on ? scale : 1f;
        if (!motion) {
            v.setScaleX(s);
            v.setScaleY(s);
            return;
        }
        v.animate().scaleX(s).scaleY(s).setDuration(on ? 220 : 150)
                .setInterpolator(on ? new OvershootInterpolator(1.3f) : new DecelerateInterpolator()).start();
    }

    private String s(int id) {
        return getString(id);
    }

    private int dp(float v) {
        return Math.round(v * density);
    }

    private Typeface font(boolean medium) {
        if (UiFont.active(this)) return UiFont.get(this, medium ? R.string.font_medium : R.string.font_regular);
        return Typeface.create(medium ? "sans-serif-medium" : "sans-serif", Typeface.NORMAL);
    }

    private TextView text(String value, float sp, int color, boolean medium) {
        TextView t = new TextView(this);
        t.setText(value);
        t.setTextSize(sp);
        t.setTextColor(color);
        t.setIncludeFontPadding(false);
        t.setTypeface(font(medium));
        return t;
    }

    private GradientDrawable round(int color, float radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(radiusDp));
        return d;
    }

    private static GradientDrawable oval(int color) {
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

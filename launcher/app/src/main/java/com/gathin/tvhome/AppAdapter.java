package com.gathin.tvhome;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.ActivityOptions;
import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.DisplayMetrics;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.dynamicanimation.animation.DynamicAnimation;
import androidx.dynamicanimation.animation.SpringAnimation;
import androidx.dynamicanimation.animation.SpringForce;
import androidx.recyclerview.widget.RecyclerView;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * App tiles. The first {@link MainActivity#COLUMNS} positions are the pinned dock (favourites, fixed order,
 * then empty slots up to a full row, see {@link DockSlots}), then the module cards the owner chose to show
 * (by label), the rest is alphabetical.
 */
public class AppAdapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {

    interface TileListener {
        void onTileFocused(int position, View card);

        /** Called for a D-pad direction key on a tile. Return true when handled (focus stays put). */
        boolean onTileVerticalKey(int position, int keyCode);

        void onLibraryRequested();
        void onLibraryFocused();
        /** Hold OK on a tile: the activity shows the tile menu (move, remove from Home, app info). */
        void onTileLongPress(int position, View card);
        void onLibraryUp();
        /** A tile whose launch_actions entry is "input:<id>": switch to that TV input instead of opening an app. */
        void onOpenInput(String inputId);
    }

    static final class Entry {
        static final int APP = 0, HOME_SETTINGS = 1, CARD = 2, EMPTY = 3;

        final int kind;
        final String label;
        final ComponentName component;
        final String pkg;
        final Drawable banner;
        final Drawable icon;
        /** Text under the tile when it is focused in the grid: the label, plus the caption for a card. */
        final String name;
        /** Ambient glow colour; 0 until sampled from the banner, or the card's accent from the start. */
        int ambient;
        /** uniform_tiles card fill, top and bottom colour; null until sampled from the icon. */
        int[] backdrop;
        /** TileArt's copy of the banner for a tile tileArtW by tileArtH px (focused), once made; main thread only. */
        Drawable tileArt;
        int tileArtW, tileArtH;
        boolean tileArtPending;

        Entry(String label, ComponentName component, Drawable banner, Drawable icon) {
            this(APP, label, component, banner, icon, null, 0);
        }

        Entry(int kind, String label, ComponentName component, Drawable banner, Drawable icon, String caption, int accent) {
            this.kind = kind;
            this.label = label;
            this.component = component;
            this.pkg = component.getPackageName();
            this.banner = banner;
            this.icon = icon;
            this.name = caption == null ? label : label + " \u00B7 " + caption;
            this.ambient = accent;
        }
    }

    static final float FOCUS_SCALE = 1.10f;
    /** focus_style lift: how far a focused tile grows (tvOS 26's press shots measure about 1.2x), how high it rises
     *  for its shadow, and how far it tilts toward the way focus moved before it settles. */
    static final float LIFT_SCALE = 1.2f, LIFT_Z_DP = 14f, LIFT_TILT = 6f;
    /** focus_style tvos: the calmer lift. A tenth larger (the row stays a row), lower, and sprung rather than eased. */
    static final float TVOS_SCALE = 1.1f, TVOS_Z_DP = 12f;
    /** Design size of a tile (dp); tiles shrink from here when the columns don't fit, see tileWidthPx. */
    static final float DESIGN_W_DP = 180f, DESIGN_H_DP = 101f;

    /**
     * Tile width for a grid of this inner width: the cell minus room for the focus zoom and the glass
     * highlight, capped at the design size so 4 columns on a 1080p TV look exactly as before.
     */
    static int tileWidthPx(int innerWidthPx, int columns, float density) {
        int design = Math.round(DESIGN_W_DP * density);
        if (innerWidthPx <= 0 || columns <= 0) return design;
        int cell = innerWidthPx / columns;
        int fit = (int) ((cell - 12 * density) / FOCUS_SCALE);
        return Math.max(Math.round(80 * density), Math.min(design, fit));
    }

    /**
     * home_inset: the side padding (px) of the grid's column that puts the first tile's edge {@code edge} px from the
     * screen's, with the grid's own {@code gridPad} inside it; the tiles grow or shrink with the room
     * (tileWidthPx), so the padding is found by halving.
     */
    static int sidePaddingFor(int edge, int screenW, int columns, int gridPad, float density) {
        int lo = 0, hi = Math.max(0, edge);
        while (lo < hi) {
            int p = (lo + hi + 1) / 2;
            int inner = screenW - 2 * (p + gridPad);
            int at = p + gridPad + (inner / columns - tileWidthPx(inner, columns, density)) / 2;
            if (at <= edge) lo = p;
            else hi = p - 1;
        }
        return lo;
    }

    static int tileHeightPx(int tileWidthPx) {
        return Math.round(tileWidthPx * DESIGN_H_DP / DESIGN_W_DP);
    }

    /** Height of one grid item: the tile, the name label under it and the item's own padding. */
    static int itemHeightPx(int tileHeightPx, float density) {
        return itemHeightPx(tileHeightPx, true, density);
    }

    /** The same for either layout: the plain grid (dock_row false) uses the compact spacing. */
    static int itemHeightPx(int tileHeightPx, boolean dockRow, float density) {
        return tileHeightPx + Math.round((dockRow ? ITEM_EXTRA_DP : COMPACT_ITEM_EXTRA_DP) * density);
    }

    /** tile_names false (with dock_row): the item is the tile and its padding, NO_NAMES_ITEM_EXTRA_DP. */
    static int itemHeightPx(int tileHeightPx, boolean dockRow, boolean names, float density) {
        if (names || !dockRow) return itemHeightPx(tileHeightPx, dockRow, density);
        return tileHeightPx + Math.round(NO_NAMES_ITEM_EXTRA_DP * density);
    }

    /** tile_names false: 8dp above the tile and 16dp under it, so rows sit about a third of a tile apart, as on tvOS. */
    static final float NO_NAMES_ITEM_EXTRA_DP = 8 + 16;

    /**
     * dock_row false: 4dp padding above and below, a 4dp gap and a 20dp name label, and 16dp kept under the last
     * row. The plain grid fits more rows on the screen, and with item_app.xml's roomier spacing the tiles came
     * out small with wide gaps between them.
     */
    static final float COMPACT_ITEM_EXTRA_DP = 4 + 4 + 4 + 20;
    static final float COMPACT_BOTTOM_ROOM_DP = 16;

    /** item_app.xml: 8dp padding above and below, a 7dp gap and the 22dp name label under the tile. */
    static final float ITEM_EXTRA_DP = 45;
    /** DockDecoration's offsets above and below the dock row. */
    static final float DOCK_EXTRA_DP = 6 + 12;
    /** Room kept under the last row rows_below_dock asks for (MainActivity places the dock with the same). */
    static final float BOTTOM_ROOM_DP = 30;
    /** Room kept above the dock for the dock title (48sp hero name plus its 40dp gap) when dock_title is on. */
    static final float TITLE_ROOM_DP = 104;
    /** dock_row false: room above the first row for its zoom and glass (MainActivity places the grid with it). */
    static final float TOP_ROOM_DP = 12;

    /**
     * Tile width that fits the columns across and, with rows_below_dock > 0, the dock (with its title above it,
     * if shown) plus that many rows down the grid's height; the smaller wins. With rows_below_dock = 0, or before
     * the grid has a height, only the width counts, as before. Without this, 2 or 3 rows below the dock did not
     * fit: the dock was pushed to the top and its title drew over the clock. With dock_row false there is no band
     * or title to make room for: the first row plus rows_below_dock rows fit under a small top margin.
     */
    static int tileWidthPx(int innerWidthPx, int gridHeightPx, int columns, int rowsBelowDock, boolean dockTitle,
                           boolean dockRow, float density) {
        int w = tileWidthPx(innerWidthPx, columns, density);
        if (gridHeightPx <= 0 || rowsBelowDock <= 0) return w;
        float reserved = (dockRow ? DOCK_EXTRA_DP + BOTTOM_ROOM_DP + (dockTitle ? TITLE_ROOM_DP : 0)
                : TOP_ROOM_DP + COMPACT_BOTTOM_ROOM_DP) * density;
        float perItem = (gridHeightPx - reserved) / (rowsBelowDock + 1);
        float tileH = perItem - (dockRow ? ITEM_EXTRA_DP : COMPACT_ITEM_EXTRA_DP) * density;
        int byHeight = Math.round(tileH * DESIGN_W_DP / DESIGN_H_DP);
        // Shrink at most to MIN_HEIGHT_FIT of the width-only size. Below that the tiles look lost in their wide
        // columns (2 rows under a titled dock came out at 80dp); the rows that still don't fit run off the bottom
        // and scroll, and MainActivity keeps the title's room above the dock.
        return Math.max(Math.max(Math.round(80 * density), Math.round(w * MIN_HEIGHT_FIT)), Math.min(w, byHeight));
    }

    /** The smallest share of the width-only tile size that fitting rows_below_dock into the height may go to. */
    static final float MIN_HEIGHT_FIT = 0.85f;

    private final Context ctx;
    private final int rowsBelowDock;
    private final boolean dockTitle;
    /** The owner's saved order (reorder button, Order): key -> rank. Empty when there is none or it no longer applies. */
    private Map<String, Integer> savedRanks = Collections.emptyMap();
    /** Dock size recorded with the saved order (Order.docked), or -1: then dock_apps says which tiles are docked. */
    private int savedDocked = -1;
    /** Reorder mode: no empty dock slots, so every position holds a tile that can move. */
    private boolean reordering;
    private final TileListener listener;
    private final int dockSize;
    /** config dock_row: false makes the dock apps the first tiles of one plain grid (names shown, no empty slots). */
    private final boolean dockRow;
    /** config single_row: tiles sit in one sideways row, each as wide as a grid column would be. */
    private final boolean singleRow;
    /** config always_show_names: the alpha of an unfocused tile's name (0 hides it). */
    private final float restNameAlpha;
    /** tile_names: false leaves the name label out of every tile (GONE, so it takes no room either). */
    private final boolean tileNames;
    /** cinematic_home: only then does a launch record the last-opened app the shelf uses. */
    private final boolean cinematic;
    /** Dock order (config.xml dock_apps, or a theme's config.json). */
    private final List<String> favourites;
    /** Grid apps fill the dock slots dock_apps leaves free (config.xml, fill_dock). */
    private final boolean fillDock;
    /** Dock apps found at the last reload, and the empty slots after them. */
    private int docked, emptySlots;
    /** Never shown as tiles (res/values/config.xml, hidden_apps). */
    private final Set<String> hidden;
    /** Apps pre-seeded into the App library's "added" set (config.xml library_apps); empty by default. */
    private final Set<String> libraryPreload;
    private final boolean animations;
    private final boolean advancedEffects;
    private final boolean showLibrary;
    /** home_all_apps: every launcher entry is a tile, and the library's own additions and removals don't count. */
    private final boolean homeAllApps;
    /** dock_names false: the dock row never shows a name under its focused tile (the shelf's title names it). */
    private final boolean dockNames;
    /** Packages with a leanback entry at the last reload(): their tiles launch with the leanback category. */
    private Set<String> leanbackPackages = new HashSet<>();
    private final boolean showHomeSettings;
    /** Calmer motion for weak GPUs (config.xml, reduced_motion): no overshoot, shorter fades. */
    private final boolean reducedMotion;
    /** The focus zoom may overshoot (config.xml, focus_overshoot). */
    private final boolean focusOvershoot;
    /** Package to the action its tile sends instead of the start screen (config.xml, launch_actions). */
    private final Map<String, String> launchActions;
    /** Hold OK opens the activity's tile menu (config.xml, tile_menu); false opens App info, as before. */
    private final boolean tileMenu;
    /** Tile names and bundled banners that replace the app's own (config.xml, app_labels and app_banners). */
    private final Map<String, String> appLabels, appBanners;
    /** Every app tile is its icon on a card tinted from that icon, never its banner (config.xml, uniform_tiles). */
    private final boolean uniformTiles;
    /** Packages drawn from their icon and name even when they have a banner (config.xml icon_tiles). */
    private final Set<String> iconTiles;
    private final List<Entry> items = new ArrayList<>();
    /** focus_style lift (needs animations): the tile rises instead of the glass highlight; see Holder. */
    private final boolean lift;
    /** focus_style tvos (with lift): springs, a lit rim, the other tiles dimmed; see Holder.springLift. */
    private final boolean tvos;
    /** launch_zoom: an app's window grows out of the tile that opened it. */
    private final boolean launchZoom;

    AppAdapter(Context ctx, TileListener listener, int dockSize, Config cfg) {
        this.ctx = ctx;
        this.listener = listener;
        this.dockSize = dockSize;
        this.favourites = cfg.dockApps;
        this.fillDock = cfg.fillDock;
        this.hidden = new HashSet<>(cfg.hiddenApps);
        this.libraryPreload = new HashSet<>(cfg.libraryApps);
        this.animations = cfg.animations;
        this.advancedEffects = cfg.animations && cfg.advancedEffects;
        this.showHomeSettings = cfg.showHomeSettingsShortcut;
        this.homeAllApps = cfg.homeAllApps;
        this.dockNames = cfg.dockNames;
        this.showLibrary = LibraryApps.showPill(cfg.appLibrary && !cfg.homeAllApps, cfg.libraryButton, cfg.showLibraryPill);
        this.reducedMotion = cfg.reducedMotion;
        this.focusOvershoot = cfg.focusOvershoot;
        this.rowsBelowDock = cfg.rowsBelowDock;
        this.dockTitle = cfg.dockTitle;
        this.dockRow = cfg.dockRow;
        this.singleRow = cfg.singleRow;
        this.restNameAlpha = cfg.alwaysShowNames ? 0.75f : 0f;
        this.tileNames = cfg.tileNames || !cfg.dockRow;
        this.cinematic = cfg.cinematicHome;
        this.launchActions = cfg.launchActions;
        this.iconTiles = new HashSet<>(Arrays.asList(ctx.getResources().getStringArray(R.array.icon_tiles)));
        this.tileMenu = cfg.tileMenu;
        this.appLabels = cfg.appLabels;
        this.appBanners = cfg.appBanners;
        this.uniformTiles = cfg.uniformTiles;
        this.lift = cfg.liftFocus && cfg.animations;
        this.tvos = lift && cfg.tvosFocus;
        this.launchZoom = cfg.launchZoom;
        // Tiles keep their identity across reload(), so a focused tile stays on its app instead of
        // its view being rebound to whatever app now sits in that slot.
        setHasStableIds(true);
    }

    /**
     * Rebuilds the tiles. A shown module card stands in for every tile of its package (same component,
     * so focus follows it); hidden_apps wins over a card, and a card's package in dock_apps takes that slot.
     */
    void reload(List<Cards.Card> cards, List<ResolveInfo> leanback) {
        PackageManager pm = ctx.getPackageManager();
        // The LEANBACK query is shared with the module-card check (MainActivity); copy it before adding
        // library apps so the caller's list stays as it was.
        List<ResolveInfo> found = new ArrayList<>(leanback);
        Set<String> tvPackages = new HashSet<>();
        for (ResolveInfo ri : found) if (ri.activityInfo != null) tvPackages.add(ri.activityInfo.packageName);
        leanbackPackages = tvPackages;
        // Copy before merging: LibraryApps.load() may return an immutable empty set (#419).
        Set<String> added = new HashSet<>(LibraryApps.load(ctx));
        added.addAll(libraryPreload);
        Set<String> removed = LibraryApps.loadRemoved(ctx);
        if (homeAllApps) {
            // home_all_apps: a phone app (Settings, a voice assistant) is a tile as much as a TV app is, and only
            // hidden_apps keeps one off; what the library once added or removed no longer applies.
            added.clear();
            removed = Collections.emptySet();
            Set<String> seen = new HashSet<>(tvPackages);
            for (ResolveInfo ri : pm.queryIntentActivities(
                    new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)) {
                if (ri.activityInfo != null && seen.add(ri.activityInfo.packageName)) found.add(ri);
            }
        } else if (!added.isEmpty()) {
            Set<String> seen = new HashSet<>(tvPackages);
            for (ResolveInfo ri : pm.queryIntentActivities(
                    new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)) {
                if (ri.activityInfo != null && added.contains(ri.activityInfo.packageName)
                        && seen.add(ri.activityInfo.packageName)) found.add(ri);
            }
        }
        Map<String, Cards.Card> cardByPkg = new HashMap<>();
        for (Cards.Card c : cards) cardByPkg.put(c.pkg, c);
        List<Entry> fresh = new ArrayList<>();
        // Some system apps declare two leanback entry points under one name (Sony's Timers & Clock on the
        // BRAVIA VU31), which would show as two identical tiles: keep the first per package and label.
        Set<String> seen = new HashSet<>();
        for (ResolveInfo ri : found) {
            if (ri.activityInfo == null) continue;
            String pkg = ri.activityInfo.packageName;
            boolean shown = homeAllApps ? !hidden.contains(pkg)
                    : LibraryApps.visible(tvPackages.contains(pkg), hidden.contains(pkg), added.contains(pkg), removed.contains(pkg));
            if (pkg.equals(ctx.getPackageName()) || !ri.activityInfo.exported || !shown) continue;
            ComponentName component = new ComponentName(pkg, ri.activityInfo.name);
            Cards.Card card = cardByPkg.get(pkg);
            if (card != null && !card.component.equals(component)) continue;   // the card stands in for this tile
            // Same cleaner as the card prompt: an app label with a bidi override or line separator must not
            // redraw the tile name as something else (#117).
            String label = card != null ? card.label : Cards.cleanLabel(
                    appLabels.containsKey(pkg) ? appLabels.get(pkg) : String.valueOf(ri.loadLabel(pm)), pkg);
            if (!seen.add(pkg + '\n' + label)) continue;
            Drawable banner = null;
            // uniform_tiles draws the icon, so an app's banner is never loaded. A module card keeps its banner.
            if (!(uniformTiles && card == null)) {
                banner = bundledBanner(appBanners.get(pkg));
                if (banner == null) banner = iconTiles.contains(pkg) ? iconBanner(loadIcon(pm, ri)) : loadBanner(pm, ri);
            }
            // The icon is only drawn (and sampled for the glow) when there is no banner, so a tile with a
            // banner skips loading and decoding it.
            Drawable icon = banner == null ? loadIcon(pm, ri) : null;
            if (card != null) {
                fresh.add(new Entry(Entry.CARD, label, component, banner, icon, card.caption, card.accent));
            } else {
                fresh.add(new Entry(label, component, banner, icon));
            }
        }
        Collections.sort(fresh, (a, b) -> {
            // The owner's own order first; tiles it does not know (new installs) follow by the rule below.
            int saved = Order.compare(savedRanks, a.component.flattenToShortString(), b.component.flattenToShortString());
            if (saved != 0) return saved;
            int fa = favourites.indexOf(a.pkg), fb = favourites.indexOf(b.pkg);
            if (fa >= 0 || fb >= 0) {
                if (fa < 0) return 1;
                if (fb < 0) return -1;
                return Integer.compare(fa, fb);
            }
            // Cards come right after the configured dock apps, before the alphabetical grid.
            boolean ca = a.kind == Entry.CARD, cb = b.kind == Entry.CARD;
            if (ca != cb) return ca ? -1 : 1;
            return a.label.compareToIgnoreCase(b.label);
        });
        // Retain the optional Default-home tile until dependent tile-ordering work is merged.
        if (showHomeSettings
                && pm.resolveActivity(new Intent(Settings.ACTION_HOME_SETTINGS), 0) != null) {
            fresh.add(new Entry(Entry.HOME_SETTINGS, ctx.getString(R.string.home_settings),
                    new ComponentName(ctx, HomeSettingsActivity.class), null,
                    ctx.getDrawable(R.drawable.ic_home_settings), null, 0));
        }
        docked = 0;
        while (docked < fresh.size() && isDocked(fresh.get(docked))) docked++;
        emptySlots = dockRow && !reordering ? DockSlots.empty(docked, dockSize, fresh.size(), fillDock) : 0;
        for (int i = 0; i < emptySlots; i++) {
            fresh.add(docked + i, new Entry(Entry.EMPTY, "", new ComponentName(ctx, "empty-dock-slot-" + i),
                    null, null, null, 0));
        }
        items.clear();
        items.addAll(fresh);
        notifyDataSetChanged();
    }

    /** icon_tiles: the app's icon centred on a dark banner-shaped tile, for apps whose own banner crops badly. */
    private Drawable iconBanner(Drawable icon) {
        int w = 320, h = 180, side = 104;
        android.graphics.Bitmap bmp = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888);
        android.graphics.Canvas canvas = new android.graphics.Canvas(bmp);
        canvas.drawColor(0xFF15202B);
        icon.setBounds((w - side) / 2, (h - side) / 2, (w + side) / 2, (h + side) / 2);
        icon.draw(canvas);
        return new android.graphics.drawable.BitmapDrawable(ctx.getResources(), bmp);
    }

    /**
     * The app's icon from its sharpest artwork: the xxxhdpi bucket where the app has one (an icon drawn 120 px tall on
     * a tile would otherwise be its 96 px xhdpi version scaled up). The system's own loader where that fails.
     */
    private Drawable loadIcon(PackageManager pm, ResolveInfo ri) {
        int id = ri.getIconResource();
        if (id != 0 && ri.activityInfo != null) {
            try {
                Resources resources = pm.getResourcesForApplication(ri.activityInfo.applicationInfo);
                Drawable icon = resources.getDrawableForDensity(id, DisplayMetrics.DENSITY_XXXHIGH, null);
                if (icon != null) return icon;
            } catch (PackageManager.NameNotFoundException | Resources.NotFoundException ignored) {
            }
        }
        return ri.loadIcon(pm);
    }

    /** A banner_* drawable bundled with the launcher, or null for none or a name that is not one. */
    private Drawable bundledBanner(String name) {
        if (name == null || !name.startsWith("banner_")) return null;
        int id = ctx.getResources().getIdentifier(name, "drawable", ctx.getPackageName());
        return id != 0 ? ctx.getDrawable(id) : null;
    }

    private Drawable loadBanner(PackageManager pm, ResolveInfo ri) {
        int id = ri.activityInfo.banner;
        if (id == 0) id = ri.activityInfo.applicationInfo.banner;
        Drawable banner = null;
        if (id != 0) {
            try {
                Resources resources = pm.getResourcesForApplication(ri.activityInfo.applicationInfo);
                // A bitmap at its own pixels, never stretched from a low density bucket (TileArt).
                banner = TileArt.decode(resources, id);
                if (banner == null) {
                    // A vector or a shape, or Android 8: Android's own loader, keeping at least xhdpi detail.
                    int density = Math.max(DisplayMetrics.DENSITY_XHIGH, ctx.getResources().getDisplayMetrics().densityDpi);
                    banner = resources.getDrawableForDensity(id, density, null);
                }
            } catch (PackageManager.NameNotFoundException | Resources.NotFoundException ignored) {
            }
        }
        if (banner == null) banner = ri.activityInfo.loadBanner(pm);
        // A square "banner" counts as none: the tile shows the app's icon and name instead of a blur.
        return banner != null && isBannerShaped(banner.getIntrinsicWidth(), banner.getIntrinsicHeight()) ? banner : null;
    }

    /**
     * Some apps declare a small square image as their banner (Rockchip's Media Center ships a 64 px one). Cropped
     * over a 16:9 tile it is a blur. A drawable with no intrinsic size (a colour, a shape) still fills the tile.
     */
    static boolean isBannerShaped(int width, int height) {
        return width <= 0 || height <= 0 || width >= height * 1.4f;
    }

    /** Lets go of every tile and its artwork (Home is in the background and memory is short). */
    void clear() {
        items.clear();
        notifyDataSetChanged();
    }

    @NonNull
    @Override
    public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        if (viewType == 1) {
            View row = LayoutInflater.from(ctx).inflate(R.layout.row_app_library, parent, false);
            View button = row.findViewById(R.id.btnLibrary);
            button.setSoundEffectsEnabled(!UiSounds.enabled());
            button.setOnClickListener(v -> {
                UiSounds.select();
                listener.onLibraryRequested();
            });
            button.setOnFocusChangeListener((v, focused) -> { if (focused) listener.onLibraryFocused(); });
            button.setOnKeyListener((v, key, event) -> {
                if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
                // Up, or Left back the way Right came in from the last tile, returns to the grid.
                if (key == KeyEvent.KEYCODE_DPAD_UP || key == KeyEvent.KEYCODE_DPAD_LEFT) listener.onLibraryUp();
                return key == KeyEvent.KEYCODE_DPAD_UP || key == KeyEvent.KEYCODE_DPAD_DOWN
                        || key == KeyEvent.KEYCODE_DPAD_LEFT || key == KeyEvent.KEYCODE_DPAD_RIGHT;
            });
            return new RecyclerView.ViewHolder(row) { };
        }
        View v = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_app, parent, false);
        float density = parent.getResources().getDisplayMetrics().density;
        int width = parent.getWidth() > 0 ? parent.getWidth() : parent.getMeasuredWidth();
        int inner = width - parent.getPaddingLeft() - parent.getPaddingRight();
        int w = tileWidthPx(inner, parent.getHeight(), dockSize, rowsBelowDock, dockTitle, dockRow, density), h = tileHeightPx(w);
        View card = v.findViewById(R.id.card);
        card.setSoundEffectsEnabled(!UiSounds.enabled());   // ui_sounds: launch() plays Home's own
        ViewGroup.LayoutParams cardLp = card.getLayoutParams();
        cardLp.width = w;
        cardLp.height = h;
        card.setLayoutParams(cardLp);
        View name = v.findViewById(R.id.name);
        ViewGroup.MarginLayoutParams nameLp = (ViewGroup.MarginLayoutParams) name.getLayoutParams();
        nameLp.width = w;
        nameLp.topMargin = h + Math.round((dockRow ? 7 : 4) * density);
        if (!dockRow) {
            // Compact spacing (COMPACT_ITEM_EXTRA_DP): 4dp item padding and a 20dp name instead of 8dp and 22dp.
            nameLp.height = Math.round(20 * density);
            int pad = Math.round(4 * density);
            v.setPadding(v.getPaddingLeft(), pad, v.getPaddingRight(), pad);
        }
        name.setLayoutParams(nameLp);
        if (!tileNames) {
            name.setVisibility(View.GONE);
            v.setPadding(v.getPaddingLeft(), Math.round(8 * density), v.getPaddingRight(), Math.round(16 * density));
        }
        // A sideways row would stretch a match_parent item across the whole screen: give it a grid column's width.
        if (singleRow) v.getLayoutParams().width = inner / dockSize;
        if (uniformTiles || lift) {
            // tvOS-style tile: a large centred mark, no caption inside the card. lift draws icon tiles this way too:
            // the name shows under the focused tile, so a caption inside it would say it twice.
            View icon = v.findViewById(R.id.icon);
            FrameLayout.LayoutParams iconLp = (FrameLayout.LayoutParams) icon.getLayoutParams();
            iconLp.width = iconLp.height = Math.round(h * ICON_SHARE);
            iconLp.bottomMargin = 0;
            icon.setLayoutParams(iconLp);
        } else if (h < Math.round(DESIGN_H_DP * density)) {
            // Shrunk tiles (e.g. 5 or 6 columns): scale icon and bottom margin proportionally with tile height so the label does not overlap the icon.
            View icon = v.findViewById(R.id.icon);
            FrameLayout.LayoutParams iconLp = (FrameLayout.LayoutParams) icon.getLayoutParams();
            float scale = (float) h / (DESIGN_H_DP * density);
            iconLp.width = iconLp.height = Math.round(48f * density * scale);
            iconLp.bottomMargin = Math.round(14f * density * scale);
            icon.setLayoutParams(iconLp);
            View label = v.findViewById(R.id.label);
            label.setPadding(label.getPaddingLeft(), label.getPaddingTop(), label.getPaddingRight(), Math.round(4f * density));
        }
        return new Holder(v, listener, animations, advancedEffects, reducedMotion, restNameAlpha, focusOvershoot, lift, tvos);
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
        if (isLibraryAt(position)) return;
        Holder h = (Holder) holder;
        Entry e = items.get(position);
        h.bound = e;
        if (e.kind == Entry.EMPTY) {
            // A free dock slot keeps its place in the row and the band, but shows nothing and takes no focus.
            h.card.setVisibility(View.INVISIBLE);
            h.card.setFocusable(false);
            h.name.setVisibility(tileNames ? View.INVISIBLE : View.GONE);
            h.banner.setImageDrawable(null);
            h.icon.setImageDrawable(null);
            h.card.setOnClickListener(null);
            h.card.setOnLongClickListener(null);
            return;
        }
        h.card.setVisibility(View.VISIBLE);
        h.card.setFocusable(true);
        h.name.setText(e.name);
        // The dock has no labels, unless always_show_names asks for them (DockDecoration then makes room in the band).
        // In a single row every tile is the dock's kind: the big title above names it.
        boolean dockKind = DockSlots.inDockRow(dockRow, singleRow, position, dockSize);
        // lift: the focused tile's name shows in the dock too, as under every tvOS icon (DockDecoration makes room).
        h.name.setVisibility(!tileNames ? View.GONE
                : dockKind && (!dockNames || restNameAlpha == 0f && !lift) ? View.INVISIBLE : View.VISIBLE);
        h.inDock = dockKind;
        boolean focused = h.card.isFocused();   // a rebind after reload() can hit the focused tile
        h.name.setAlpha(focused ? 1f : restNameAlpha);
        h.cancelSprings();   // a rebind sets the tile where it should be; a running spring would move it on
        h.card.setScaleX(focused && animations ? focusScale() : 1f);
        h.card.setScaleY(focused && animations ? focusScale() : 1f);
        float density = ctx.getResources().getDisplayMetrics().density;
        h.card.setTranslationY(focused && advancedEffects && !dockKind && !lift ? -4f * density : 0f);
        h.card.setTranslationZ(focused && (advancedEffects || lift) ? (lift ? h.liftZ() : 8f) * density : 0f);
        h.card.setRotationX(0f);
        h.card.setRotationY(0f);
        h.banner.setScaleX(focused && advancedEffects && !lift ? 1.035f : 1f);
        h.banner.setScaleY(focused && advancedEffects && !lift ? 1.035f : 1f);
        if (lift) {
            h.stopSweep();
            h.sheen.setAmount(focused ? 1f : 0f);
            h.sheen.setDim(tvos && !focused ? 1f : 0f);
            if (focused) h.name.setTranslationY(h.liftedNameY());
        }
        // A fully opaque banner covers the whole card (centerCrop), so the card's own fill under it is drawn for
        // nothing on every frame; keep it under banners with transparent parts and under icon tiles.
        h.card.setBackground(e.banner != null && e.banner.getOpacity() == PixelFormat.OPAQUE ? null : h.cardBackground);
        if ((uniformTiles || lift) && e.banner == null) {
            if (e.backdrop == null) e.backdrop = backdrop(e.icon, ambientColorAt(position));
            h.card.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, e.backdrop));
        }
        if (e.banner != null) {
            h.icon.setImageDrawable(null);
            h.banner.setImageDrawable(tileBanner(e, h));
            h.banner.setVisibility(View.VISIBLE);
            h.icon.setVisibility(View.GONE);
            h.label.setVisibility(View.GONE);
        } else {
            h.banner.setImageDrawable(null);
            h.banner.setVisibility(View.GONE);
            h.icon.setImageDrawable(e.icon);
            h.icon.setVisibility(View.VISIBLE);
            h.label.setText(e.label);
            h.label.setVisibility(uniformTiles || lift ? View.GONE : View.VISIBLE);
        }
        h.card.setOnClickListener(v -> launch(e, v));
        h.card.setOnLongClickListener(v -> {
            if (tileMenu) {
                int pos = h.getBindingAdapterPosition();
                if (pos != RecyclerView.NO_POSITION) listener.onTileLongPress(pos, v);
                return true;
            }
            Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + e.pkg));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            try {
                ctx.startActivity(i);
            } catch (ActivityNotFoundException ignored) {
            }
            return true;
        });
    }

    /** Opens the tile's activity by explicit component, with no extras: a card can name nothing else. */
    @SuppressWarnings("deprecation")
    private void launch(Entry e, View from) {
        UiSounds.select();
        if (e.kind == Entry.HOME_SETTINGS) {
            ctx.startActivity(new Intent(ctx, HomeSettingsActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            return;
        }
        Intent i = new Intent(Intent.ACTION_MAIN)
                .setComponent(e.component)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
        // TV apps launch with the same leanback intent as from the stock launcher or the remote, so an app
        // already running resumes instead of restarting; only phone apps added from the library use plain MAIN.
        if (leanbackPackages.contains(e.pkg)) i.addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER);
        String action = launchActions.get(e.pkg);
        String inputId = LaunchActions.inputId(action);
        if (inputId != null) {
            listener.onOpenInput(inputId);
            return;
        }
        if (action != null) {
            // NEW_TASK only: with RESET_TASK_IF_NEEDED, Android just brings a running task of the app to the front
            // ("Activity not started"), so the screen never opens while the app is up, e.g. MagentaTV's boot-time task.
            Intent byAction = LaunchActions.intent(e.pkg, action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            if (ctx.getPackageManager().resolveActivity(byAction, 0) != null) i = byAction;
        }
        try {
            // launch_zoom: the window grows out of the tile as it is drawn now (zoomed with focus). Without it, or
            // for a tile not laid out, the plain open.
            Bundle zoom = null;
            if (launchZoom && from != null && from.getWidth() > 0) {
                // The tile's screen position already includes its zoom (getLocationOnScreen maps the view's
                // matrix), so the start is its corner and only the size needs the scale.
                int w = Math.round(from.getWidth() * from.getScaleX()), h = Math.round(from.getHeight() * from.getScaleY());
                zoom = ActivityOptions.makeScaleUpAnimation(from, 0, 0, w, h).toBundle();
            }
            ctx.startActivity(i, zoom);
            // pause_key_filter_apps: stop filtering now, before the firmware's launch boost can freeze this process
            // and hold back the window event that would say so.
            GamepadPassthrough.frontApp(e.pkg);
            if (cinematic) LastOpened.record(ctx, e.pkg);
            if (zoom == null && advancedEffects && !reducedMotion && ctx instanceof Activity) {
                ((Activity) ctx).overridePendingTransition(R.anim.app_open_enter, R.anim.app_open_exit);
            }
        } catch (Exception ex) {
            Toast.makeText(ctx, ctx.getString(R.string.cant_open, e.label), Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    public int getItemCount() {
        return items.size() + (showLibrary ? 1 : 0);
    }

    int appCount() { return items.size(); }

    boolean isLibraryAt(int position) { return showLibrary && position == items.size(); }

    @Override public int getItemViewType(int position) { return isLibraryAt(position) ? 1 : 0; }

    boolean containsPackage(String pkg) {
        for (Entry entry : items) if (entry.pkg.equals(pkg)) return true;
        return false;
    }

    @Override
    public long getItemId(int position) {
        return isLibraryAt(position) ? Long.MIN_VALUE : items.get(position).component.flattenToShortString().hashCode();
    }

    /** Uses this saved order and dock size from the next reload() (Order.ranks, Order.docked). */
    void setSavedOrder(Map<String, Integer> ranks, int docked) {
        savedRanks = ranks;
        savedDocked = docked;
    }

    /**
     * A tile in the dock: one of the first savedDocked tiles of the saved order when one was recorded, so an app
     * the owner moved into the dock stays there (#499); else a dock_apps entry.
     */
    private boolean isDocked(Entry e) {
        if (savedDocked < 0) return favourites.contains(e.pkg);
        Integer rank = savedRanks.get(e.component.flattenToShortString());
        return rank != null && rank < savedDocked;
    }

    /** Reorder mode on or off; takes effect at the next reload() (empty dock slots are left out while on). */
    void setReordering(boolean on) {
        reordering = on;
    }

    boolean hasEmptySlots() {
        return emptySlots > 0;
    }

    /** Tiles that can be moved: everything but the "Default home" tile, which always stays last. */
    int movableCount() {
        int n = items.size();
        return n > 0 && items.get(n - 1).kind == Entry.HOME_SETTINGS ? n - 1 : n;
    }

    /** Keys of the movable tiles in their current order, for Order (empty dock slots are not tiles). */
    List<String> movableKeys() {
        List<String> keys = new ArrayList<>();
        for (int i = 0; i < movableCount(); i++) {
            Entry e = items.get(i);
            if (e.kind != Entry.EMPTY) keys.add(e.component.flattenToShortString());
        }
        return keys;
    }

    /** Moves one tile; the others shift by one. Stable ids keep the moved tile's view (and its focus). */
    void move(int from, int to) {
        if (from == to || from < 0 || to < 0 || from >= movableCount() || to >= movableCount()) return;
        items.add(to, items.remove(from));
        notifyItemMoved(from, to);
        // The dock row hides names by position: rebind the tiles whose side of the dock edge changed.
        if (from < dockSize || to < dockSize) {
            int lo = Math.min(from, to), hi = Math.max(from, to);
            notifyItemRangeChanged(lo, hi - lo + 1);
        }
    }

    /** Stable key for the app at a position (its component), or null. */
    String keyAt(int position) {
        return position >= 0 && position < items.size() ? items.get(position).component.flattenToShortString() : null;
    }

    /** Position of the app with this key, or -1 when it is gone. */
    int positionOf(String key) {
        if (key == null) return -1;
        for (int i = 0; i < items.size(); i++) {
            if (items.get(i).component.flattenToShortString().equals(key)) return i;
        }
        return -1;
    }

    /** Dock slots that hold an app: the whole dock unless some slots are empty. */
    int dockFilled() {
        return emptySlots > 0 ? docked : dockSize;
    }

    /** A position focus can land on: an empty dock slot gives the last dock app. */
    int focusablePosition(int position) {
        return DockSlots.focusable(position, docked, emptySlots);
    }

    String labelAt(int position) {
        return position >= 0 && position < items.size() ? items.get(position).label : "";
    }

    String packageAt(int position) {
        return position >= 0 && position < items.size() ? items.get(position).pkg : null;
    }

    /** The tile's artwork, its banner or else its icon, for the cinematic shelf's backdrop (HeroArt). */
    Drawable artworkAt(int position) {
        if (position < 0 || position >= items.size()) return null;
        Entry e = items.get(position);
        return e.banner != null ? e.banner : e.icon;
    }

    float focusScale() {
        return !animations ? 1f : lift ? (tvos ? TVOS_SCALE : LIFT_SCALE) : advancedEffects ? 1.12f : 1.10f;
    }

    /** Makes TileArt's copies, one at a time, off the main thread; started with the first. */
    private ExecutorService artWorker;
    private final Handler main = new Handler(Looper.getMainLooper());

    /**
     * The banner as the tile shows it: TileArt's sharp copy at the size of the focused tile once it is made (in the
     * background, the first time a tile shows it), the banner itself until then and where it is not a bitmap. The
     * holder still showing this entry when the copy is ready takes it at once.
     */
    private Drawable tileBanner(Entry e, Holder h) {
        ViewGroup.LayoutParams lp = h.card.getLayoutParams();
        if (!(e.banner instanceof BitmapDrawable) || lp == null || lp.width <= 0 || lp.height <= 0) return e.banner;
        float s = focusScale();
        int w = Math.round(lp.width * s), ht = Math.round(lp.height * s);
        if (e.tileArt != null && e.tileArtW == w && e.tileArtH == ht) return e.tileArt;
        if (!e.tileArtPending) {
            e.tileArtPending = true;
            Resources res = ctx.getResources();
            Drawable from = e.banner;
            if (artWorker == null) artWorker = Executors.newSingleThreadExecutor();
            artWorker.execute(() -> {
                Drawable made = TileArt.sized(res, from, w, ht);
                main.post(() -> {
                    e.tileArtPending = false;
                    e.tileArt = made;
                    e.tileArtW = w;
                    e.tileArtH = ht;
                    if (h.bound == e && h.banner.getDrawable() == from) h.banner.setImageDrawable(made);
                });
            });
        }
        return e.banner;
    }

    /** focus_style lift is on: MainActivity leaves the glass highlight out. */
    boolean lifts() {
        return lift;
    }

    /** A vivid colour sampled from the app's banner (or icon), cached per entry; a card's accent when it set one. */
    int ambientColorAt(int position) {
        if (position < 0 || position >= items.size()) return 0xFF444444;
        Entry e = items.get(position);
        if (e.ambient == 0) {
            e.ambient = (uniformTiles || lift) && e.banner == null ? dominantColor(e.icon) : vividColor(e.banner != null ? e.banner : e.icon);
        }
        return e.ambient;
    }

    /** Share of the tile height the icon takes in uniform_tiles mode (onCreateViewHolder). */
    private static final float ICON_SHARE = 0.62f;

    /**
     * The colour covering most of an icon, for a card that should read as that app: a small saturated badge
     * (a red "new" corner on a blue icon) must not win, as it can with {@link #vividColor}. Grey if none.
     */
    private static int dominantColor(Drawable live) {
        if (live == null) return 0xFF6E6E73;
        Drawable d = live.getConstantState() != null ? live.getConstantState().newDrawable().mutate() : live;
        Rect saved = new Rect(d.getBounds());
        int n = 24;
        Bitmap bmp = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888);
        d.setBounds(0, 0, n, n);
        d.draw(new Canvas(bmp));
        d.setBounds(saved);
        float[] weight = new float[12];
        float[][] sum = new float[12][3];
        float[] hsv = new float[3];
        float totalWeight = 0;
        for (int y = 0; y < n; y++) {
            for (int x = 0; x < n; x++) {
                int p = bmp.getPixel(x, y);
                if (Color.alpha(p) < 128) continue;
                Color.colorToHSV(p, hsv);
                if (hsv[1] < 0.3f || hsv[2] < 0.25f) continue;   // white, grey and black carry no hue
                int bin = (int) (hsv[0] / 30f) % 12;
                float w = hsv[1] * hsv[2];
                weight[bin] += w;
                totalWeight += w;
                sum[bin][0] += Color.red(p) * w;
                sum[bin][1] += Color.green(p) * w;
                sum[bin][2] += Color.blue(p) * w;
            }
        }
        bmp.recycle();
        if (totalWeight < n * n * 0.03f) return 0xFF6E6E73;   // a monochrome icon, like a grey gear
        int best = 0;
        for (int i = 1; i < 12; i++) if (weight[i] > weight[best]) best = i;
        if (weight[best] < n * n * 0.03f) {
            // Multicolored icon without a single dominant hue: pick its most vivid colour
            return vividColor(live);
        }
        float w = weight[best];
        return Color.rgb((int) (sum[best][0] / w), (int) (sum[best][1] / w), (int) (sum[best][2] / w));
    }

    /**
     * The uniform tile's fill. Where the icon sits on a flat colour of its own (a white or coloured rounded
     * square), the card takes that colour, so the mark reads as filling the tile as on tvOS. Otherwise a
     * gradient of the icon's main colour, deepened so the mark stands out. The card clips the corners.
     */
    private static int[] backdrop(Drawable live, int fallback) {
        int[] plate = iconPlate(live);
        if (plate != null) return plate;
        float[] hsv = new float[3];
        Color.colorToHSV(fallback, hsv);
        // Yellow darkened turns olive: lean it to amber instead.
        if (hsv[0] > 42f && hsv[0] < 70f && hsv[1] > 0.3f) hsv[0] = 36f;
        hsv[2] = Math.min(hsv[2], 0.62f);
        int top = Color.HSVToColor(hsv);
        hsv[2] *= 0.6f;
        return new int[]{top, Color.HSVToColor(hsv)};
    }

    /**
     * The plate an icon's artwork sits on (a flat or vertically graded rounded square), carried out to the
     * card's top and bottom edges so the mark reads as filling the tile; null when the icon has no
     * opaque plate (a bare mark on transparency).
     */
    private static int[] iconPlate(Drawable live) {
        if (live == null) return null;
        Drawable d = live.getConstantState() != null ? live.getConstantState().newDrawable().mutate() : live;
        Rect saved = new Rect(d.getBounds());
        int n = 48;
        Bitmap bmp = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888);
        d.setBounds(0, 0, n, n);
        d.draw(new Canvas(bmp));
        d.setBounds(saved);
        // Just inside a rounded square's corners; one side may go a step further in, past a corner badge.
        // An icon padded on both sides is a small plate in the middle, which no fill would meet.
        int topRow = 7, bottomRow = n - 8;
        int a = plateColor(bmp, topRow, n), b = plateColor(bmp, bottomRow, n);
        if (a == 0) {
            for (int r : new int[]{5, 6, 4, 10}) {
                int c = plateColor(bmp, r, n);
                if (c != 0) { a = c; topRow = r; break; }
            }
        }
        if (b == 0) {
            for (int r : new int[]{n - 6, n - 7, n - 5, n - 11}) {
                int c = plateColor(bmp, r, n);
                if (c != 0) { b = c; bottomRow = r; break; }
            }
        }
        bmp.recycle();
        if (a == 0 || b == 0) return null;
        // The sampled rows sit at these heights of the tile; extend the line through them to its edges. A row
        // taken further in sits on artwork-side plate, so its slope is less certain: cap how far it reaches.
        float margin = (1f - ICON_SHARE) / 2f;
        float yA = margin + ICON_SHARE * topRow / n, yB = margin + ICON_SHARE * bottomRow / n;
        float t0 = -yA / (yB - yA), t1 = (1f - yA) / (yB - yA);
        if (topRow != 7 || bottomRow != n - 8) {
            t0 = Math.max(-0.35f, t0);
            t1 = Math.min(1.35f, t1);
        }
        return new int[]{mix(a, b, t0), mix(a, b, t1)};
    }

    /** {@link #plateColor(int[])} of row y, between the same insets as the row's distance from the edge. */
    private static int plateColor(Bitmap bmp, int y, int n) {
        int inset = Math.min(y, n - 1 - y);
        int[] row = new int[n - 2 * inset];
        bmp.getPixels(row, 0, row.length, inset, y, row.length, 1);
        return plateColor(row);
    }

    /** The colour most of a row shares, ignoring artwork that crosses it; 0 if the row is not mostly plate. */
    private static int plateColor(int[] row) {
        int[] r = new int[row.length], g = new int[row.length], b = new int[row.length];
        int opaque = 0;
        for (int p : row) {
            if (Color.alpha(p) < 240) continue;
            r[opaque] = Color.red(p);
            g[opaque] = Color.green(p);
            b[opaque] = Color.blue(p);
            opaque++;
        }
        if (opaque < row.length * 0.9f) return 0;
        int mr = median(r, opaque), mg = median(g, opaque), mb = median(b, opaque);
        long sr = 0, sg = 0, sb = 0;
        int close = 0;
        for (int i = 0; i < opaque; i++) {
            if (Math.abs(r[i] - mr) + Math.abs(g[i] - mg) + Math.abs(b[i] - mb) >= 48) continue;
            sr += r[i];
            sg += g[i];
            sb += b[i];
            close++;
        }
        if (close < row.length * 0.7f) return 0;
        return Color.rgb((int) (sr / close), (int) (sg / close), (int) (sb / close));
    }

    private static int median(int[] values, int count) {
        int[] sorted = Arrays.copyOf(values, count);
        Arrays.sort(sorted);
        return sorted[count / 2];
    }

    /** a + (b - a) * t per channel, clamped; t outside 0..1 extrapolates. */
    private static int mix(int a, int b, float t) {
        return Color.rgb(clamp(Color.red(a) + (Color.red(b) - Color.red(a)) * t),
                clamp(Color.green(a) + (Color.green(b) - Color.green(a)) * t),
                clamp(Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t));
    }

    private static int clamp(float v) {
        return Math.max(0, Math.min(255, Math.round(v)));
    }

    private static int vividColor(Drawable live) {
        if (live == null) return 0xFF444444;
        // Draw a private copy: changing the bounds of the drawable an ImageView shows would blank the tile.
        Drawable d = live.getConstantState() != null ? live.getConstantState().newDrawable().mutate() : live;
        Rect saved = new Rect(d.getBounds());
        int n = 12;
        Bitmap bmp = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        d.setBounds(0, 0, n, n);
        d.draw(c);
        d.setBounds(saved);
        int[] px = new int[n * n];
        bmp.getPixels(px, 0, n, 0, 0, n, n);
        bmp.recycle();
        float[] hsv = new float[3];
        int best = 0xFF444444;
        float bestScore = -1f;
        long r = 0, g = 0, b = 0;
        for (int p : px) {
            int pr = (p >> 16) & 0xFF, pg = (p >> 8) & 0xFF, pb = p & 0xFF;
            r += pr;
            g += pg;
            b += pb;
            int max = Math.max(pr, Math.max(pg, pb));
            int min = Math.min(pr, Math.min(pg, pb));
            float sat = max == 0 ? 0f : (max - min) / (float) max;
            float val = max / 255f;
            float score = sat * Math.min(1f, val * 1.4f);   // saturated and not too dark
            if (score > bestScore) {
                bestScore = score;
                best = p;
            }
        }
        if (bestScore < 0.25f) {   // nearly monochrome banner (e.g. white): use its average, lifted
            int avg = Color.rgb((int) (r / (n * n)), (int) (g / (n * n)), (int) (b / (n * n)));
            Color.colorToHSV(avg, hsv);
            hsv[2] = Math.max(hsv[2], 0.55f);
            return Color.HSVToColor(hsv);
        }
        Color.colorToHSV(best, hsv);
        hsv[1] = Math.min(1f, hsv[1] * 1.1f);
        hsv[2] = Math.max(0.5f, hsv[2]);
        return Color.HSVToColor(hsv);
    }

    /** Corner radius for a tile of this width: 16dp at the design width, proportionally less when smaller. */
    static float cornerRadius(int tileWidthPx, float density) {
        return 16f * density * Math.min(1f, tileWidthPx / (DESIGN_W_DP * density));
    }

    static final class Holder extends RecyclerView.ViewHolder {
        final View card;
        /** item_app.xml's tile_bg: the dark card behind an icon tile, or behind a banner that has transparent parts. */
        final Drawable cardBackground;
        final ImageView banner;
        final ImageView icon;
        final TextView label;
        final TextView name;
        final boolean animations;
        final boolean advancedEffects;
        final boolean reducedMotion;
        /** Alpha of the name while the tile is not focused (always_show_names). */
        final float restNameAlpha;
        final boolean overshoot;
        /** A dock tile: it grows in place without advanced_effects' lift, which reads as off-centre in the band (#2135). */
        boolean inDock;
        /** The entry this holder shows now (TileArt's copy arrives later and goes only to its own entry's holder). */
        Entry bound;
        /** focus_style lift: the tile rises with its own light (FocusSheen) instead of the glass highlight. */
        final boolean lift;
        /** focus_style tvos: springs instead of the eased lift, a lit rim instead of the sweep (springLift). */
        final boolean tvos;
        final FocusSheen sheen;
        private ValueAnimator sweep;
        private SpringAnimation springX, springY, springZ;
        /** tvos: the rim light and the unfocused shade, faded together. */
        private ValueAnimator light;

        /** The arrow that last moved focus off a tile, and when: the tile it lands on tilts and sweeps that way. */
        private static int moveKey;
        private static long moveAt;

        Holder(View v, TileListener listener, boolean animations, boolean advancedEffects,
               boolean reducedMotion, float restNameAlpha, boolean overshoot, boolean lift, boolean tvos) {
            super(v);
            card = v.findViewById(R.id.card);
            cardBackground = card.getBackground();
            banner = v.findViewById(R.id.banner);
            icon = v.findViewById(R.id.icon);
            label = v.findViewById(R.id.label);
            name = v.findViewById(R.id.name);
            this.animations = animations;
            this.advancedEffects = advancedEffects;
            this.reducedMotion = reducedMotion;
            this.restNameAlpha = restNameAlpha;
            this.overshoot = overshoot;
            this.lift = lift;
            this.tvos = tvos;
            final float density = v.getResources().getDisplayMetrics().density;
            this.sheen = lift ? new FocusSheen(tvos, density) : null;
            if (lift) card.setForeground(sheen);

            card.setOutlineProvider(new ViewOutlineProvider() {
                @Override
                public void getOutline(View view, Outline outline) {
                    // 16dp at the design width, scaled down with the tile so small tiles keep the same shape.
                    outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), cornerRadius(view.getWidth(), density));
                }
            });
            card.setClipToOutline(true);

            card.setOnKeyListener((view, keyCode, event) -> {
                if (lift && (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER)) {
                    // Pressed, the lifted tile sinks a little, as a tvOS icon does under a click; the click itself
                    // still comes from the key's release.
                    if (tvos) {
                        if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                            pressTo(view, true, density);
                        } else if (event.getAction() == KeyEvent.ACTION_UP && view.isFocused()) {
                            pressTo(view, false, density);
                        }
                        return false;
                    }
                    if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                        view.animate().scaleX(LIFT_SCALE * 0.95f).scaleY(LIFT_SCALE * 0.95f)
                                .translationZ(LIFT_Z_DP * 0.5f * density).setDuration(90).start();
                    } else if (event.getAction() == KeyEvent.ACTION_UP && view.isFocused()) {
                        view.animate().scaleX(LIFT_SCALE).scaleY(LIFT_SCALE)
                                .translationZ(LIFT_Z_DP * density).setDuration(160).start();
                    }
                    return false;
                }
                if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
                if (keyCode != KeyEvent.KEYCODE_DPAD_UP && keyCode != KeyEvent.KEYCODE_DPAD_DOWN
                        && keyCode != KeyEvent.KEYCODE_DPAD_LEFT && keyCode != KeyEvent.KEYCODE_DPAD_RIGHT) return false;
                moveKey = keyCode;
                moveAt = SystemClock.uptimeMillis();
                int pos = getBindingAdapterPosition();
                return listener != null && pos != RecyclerView.NO_POSITION && listener.onTileVerticalKey(pos, keyCode);
            });

            card.setOnFocusChangeListener((view, focused) -> {
                view.animate().cancel();
                banner.animate().cancel();
                name.animate().cancel();
                float scale = !animations ? 1f : advancedEffects ? 1.12f : 1.10f;
                float s = focused ? scale : 1f;
                if (lift) {
                    liftTo(view, focused, density);
                } else if (!animations) {
                    view.setScaleX(1f);
                    view.setScaleY(1f);
                    view.setTranslationY(0f);
                    view.setTranslationZ(0f);
                    banner.setScaleX(1f);
                    banner.setScaleY(1f);
                    name.setAlpha(focused ? 1f : restNameAlpha);
                    name.setTranslationY(0f);
                } else if (reducedMotion) {
                    // A short zoom with no hardware layer: building a layer for so short an animation costs more
                    // frames than it saves. The name just appears instead of fading.
                    view.animate().scaleX(s).scaleY(s)
                            .translationY(focused && advancedEffects && !inDock ? -4f * density : 0f)
                            .translationZ(focused && advancedEffects ? 8f * density : 0f)
                            .setDuration(focused ? Motion.REDUCED_MS : 60)
                            .setInterpolator(new DecelerateInterpolator())
                            .start();
                    name.setAlpha(focused ? 1f : restNameAlpha);
                    // Same place as the full motion's slide ends: the layout's -6dp is only its starting point, and
                    // left there the name overlaps the zoomed tile.
                    // Only on focus: snapping it back to -6dp while it fades out would jump it up over the tile.
                    if (focused) name.setTranslationY(density * 4f);
                } else {
                    view.animate().scaleX(s).scaleY(s)
                            .translationY(focused && advancedEffects && !inDock ? -4f * density : 0f)
                            .translationZ(focused && advancedEffects ? 8f * density : 0f)
                            .setDuration(advancedEffects ? (focused ? 220 : 170) : (focused ? 260 : 180))
                            .setInterpolator(focused && !overshoot ? new DecelerateInterpolator(1.5f)
                                    : new OvershootInterpolator(focused ? (advancedEffects ? 0.7f : 1.6f) : 0f))
                            .withLayer().start();
                    if (advancedEffects) {
                        banner.animate().scaleX(focused ? 1.035f : 1f).scaleY(focused ? 1.035f : 1f)
                                .setDuration(280).start();
                    }
                    name.animate().alpha(focused ? 1f : restNameAlpha)
                            .translationY(focused ? density * 4f : -density * 6f)
                            .setDuration(220).start();
                }
                int pos = getBindingAdapterPosition();
                if (focused && listener != null && pos != RecyclerView.NO_POSITION) {
                    listener.onTileFocused(pos, view);
                }
            });
        }

        /**
         * focus_style lift. Focused: the tile grows to LIFT_SCALE and rises (its outline casts the shadow), starting
         * tilted toward the arrow that brought focus and settling flat, while a band of light crosses it that way.
         * Unfocused: back down, flat, unlit. Rotation, scale and Z are view properties, so the GPU does all of it.
         */
        private void liftTo(View view, boolean focused, float density) {
            if (tvos) {
                springLift(view, focused, density);
                return;
            }
            stopSweep();
            int key = SystemClock.uptimeMillis() - moveAt < 400 ? moveKey : 0;
            if (focused) {
                view.setRotationY(key == KeyEvent.KEYCODE_DPAD_RIGHT ? LIFT_TILT : key == KeyEvent.KEYCODE_DPAD_LEFT ? -LIFT_TILT : 0f);
                view.setRotationX(key == KeyEvent.KEYCODE_DPAD_DOWN ? -LIFT_TILT : key == KeyEvent.KEYCODE_DPAD_UP ? LIFT_TILT : 0f);
            }
            view.animate().scaleX(focused ? LIFT_SCALE : 1f).scaleY(focused ? LIFT_SCALE : 1f)
                    .translationZ(focused ? LIFT_Z_DP * density : 0f).translationY(0f)
                    .rotationX(0f).rotationY(0f)
                    .setDuration(reducedMotion ? Motion.REDUCED_MS : focused ? 320 : 200)
                    .setInterpolator(new DecelerateInterpolator(focused ? 2f : 1.5f))
                    .start();
            name.animate().alpha(focused ? 1f : restNameAlpha)
                    .translationY(focused ? liftedNameY() : -density * 6f)
                    .setDuration(220).start();
            if (!focused) {
                sheen.setAmount(0f);
                return;
            }
            if (reducedMotion) {
                sheen.setAmount(1f);
                return;
            }
            int direction = key == KeyEvent.KEYCODE_DPAD_LEFT ? -1 : 1;
            sweep = ValueAnimator.ofFloat(0f, 1f);
            sweep.setDuration(700);
            sweep.setInterpolator(new DecelerateInterpolator(1.4f));
            sweep.addUpdateListener(a -> {
                float t = (float) a.getAnimatedValue();
                sheen.setAmount(Math.min(1f, t * 4f));
                sheen.setSweep(t, direction);
            });
            sweep.addListener(new android.animation.AnimatorListenerAdapter() {
                @Override
                public void onAnimationEnd(android.animation.Animator animation) {
                    sheen.setSweep(-1f, direction);
                }
            });
            sweep.start();
        }

        /** Ends a running sweep; the top light stays as it is. */
        void stopSweep() {
            if (sweep != null) {
                sweep.cancel();
                sweep = null;
            }
            if (sheen != null) sheen.setSweep(-1f, 1);
        }

        /** Where the name sits under a lifted tile: clear of the part of the tile the zoom adds below it. */
        float liftedNameY() {
            float density = card.getResources().getDisplayMetrics().density;
            return card.getHeight() * (liftScale() - 1f) / 2f + 2f * density;
        }

        float liftScale() {
            return tvos ? TVOS_SCALE : LIFT_SCALE;
        }

        /** How high a lifted tile rises, in dp (its shadow). */
        float liftZ() {
            return tvos ? TVOS_Z_DP : LIFT_Z_DP;
        }

        private SpringAnimation spring(DynamicAnimation.ViewProperty property, float minChange) {
            SpringAnimation s = new SpringAnimation(card, property);
            s.setSpring(new SpringForce());
            s.setMinimumVisibleChange(minChange);
            return s;
        }

        /** Springs the tile's scale and height to these, with this spring (or the reduced-motion one). */
        private void springTo(float scale, float z, float stiffness, float damping) {
            if (springX == null) {
                springX = spring(DynamicAnimation.SCALE_X, DynamicAnimation.MIN_VISIBLE_CHANGE_SCALE);
                springY = spring(DynamicAnimation.SCALE_Y, DynamicAnimation.MIN_VISIBLE_CHANGE_SCALE);
                springZ = spring(DynamicAnimation.TRANSLATION_Z, DynamicAnimation.MIN_VISIBLE_CHANGE_PIXELS);
            }
            for (SpringAnimation s : new SpringAnimation[]{springX, springY, springZ}) {
                if (reducedMotion) Motion.reduce(s);
                else s.getSpring().setStiffness(stiffness).setDampingRatio(damping);
            }
            springX.animateToFinalPosition(scale);
            springY.animateToFinalPosition(scale);
            springZ.animateToFinalPosition(z);
        }

        void cancelSprings() {
            if (springX == null) return;
            springX.cancel();
            springY.cancel();
            springZ.cancel();
            if (light != null) light.cancel();
        }

        /**
         * focus_style tvos. Focused: the tile springs a tenth larger and up to its shadow, a little past and back, as a
         * tvOS icon settles; its rim lights and the shade lifts off it. Unfocused: back down with no bounce, shaded.
         * Springs run in real time whatever the TV's animator scale, and pick up from wherever an interrupted one was.
         */
        private void springLift(View view, boolean focused, float density) {
            view.setRotationX(0f);
            view.setRotationY(0f);
            view.setTranslationY(0f);
            springTo(focused ? TVOS_SCALE : 1f, focused ? TVOS_Z_DP * density : 0f,
                    focused ? 380f : 520f, focused ? 0.72f : 1f);
            fadeLight(focused);
            name.animate().alpha(focused ? 1f : restNameAlpha)
                    .translationY(focused ? liftedNameY() : -density * 6f)
                    .setDuration(240).start();
        }

        /** tvos: OK down sinks the tile a little, quickly; up springs it back with a small bounce. */
        private void pressTo(View view, boolean pressed, float density) {
            if (pressed) springTo(TVOS_SCALE * 0.95f, TVOS_Z_DP * 0.4f * density, 1400f, 1f);
            else springTo(TVOS_SCALE, TVOS_Z_DP * density, 600f, 0.6f);
        }

        private void fadeLight(boolean focused) {
            if (light != null) light.cancel();
            float fromAmount = sheen.amount(), fromDim = sheen.dim();
            float toAmount = focused ? 1f : 0f, toDim = focused ? 0f : 1f;
            light = ValueAnimator.ofFloat(0f, 1f);
            light.setDuration(reducedMotion ? Motion.REDUCED_MS : focused ? 280 : 220);
            light.setInterpolator(new DecelerateInterpolator(1.5f));
            light.addUpdateListener(a -> {
                float t = a.getAnimatedFraction();
                sheen.setAmount(fromAmount + (toAmount - fromAmount) * t);
                sheen.setDim(fromDim + (toDim - fromDim) * t);
            });
            light.start();
        }
    }
}

package com.gathin.tvhome;

import android.animation.ArgbEvaluator;
import android.animation.ValueAnimator;
import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioManager;
import android.media.tv.TvInputInfo;
import android.media.tv.TvInputManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.TextUtils;
import android.text.format.DateFormat;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.AccelerateInterpolator;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Control Center, as on Apple TV: hold the remote's Home button (HomeKeyService with the app_keys entries
 * "KEYCODE_HOME:home" and "hold:KEYCODE_HOME:control_center") and a glass panel comes down in the top right corner,
 * over Home, an app or an HDMI input alike. Under the time, round buttons for the inputs, sound, network, screen
 * saver, sleep, sleep timer and Settings; the focused one's name and state below them. Inputs, Sound and Sleep Timer
 * open a list under the buttons; the others act at once. Sleep and Sleep Timer need the key helper bound (its
 * lock-screen action is the TV's standby) and are left out without it.
 *
 * The panel itself; a host shows it. HomeKeyService puts it in an accessibility overlay window (ControlCenterOverlay),
 * which leaves the activity behind running: Xiaomi's HDMI player tears its picture and sound down whenever another
 * activity covers it, even a translucent one, and takes about half a second to bring them back. Without the helper
 * ControlCenterActivity shows it instead. Back closes an open list, then the panel.
 */
final class ControlCenter {

    /** Shows the panel and takes it down. */
    interface Host {
        /** Remove the panel now; the action that closed it may open something else right after. */
        void dismiss();
    }

    private final Context ctx;
    private final Host host;
    private final FrameLayout root;

    private static final int BUTTON_BG = 0x26FFFFFF, BUTTON_BG_FOCUSED = 0xFFFFFFFF;
    private static final int GLYPH = 0xF2FFFFFF, GLYPH_FOCUSED = 0xFF16161A;
    private static final int ROW_BG = 0x00FFFFFF, ROW_BG_FOCUSED = 0xFFFFFFFF, CELL_BG = 0x17FFFFFF;
    private static final int TEXT = 0xFFFFFFFF, TEXT_FOCUSED = 0xFF16161A;
    private static final int VALUE = 0x99FFFFFF, VALUE_FOCUSED = 0xFF63636B;
    private static final int TRACK = 0x33FFFFFF, TRACK_FOCUSED = 0x2616161A;
    private static final int COLUMNS = 4;
    /** Product names that get the controller glyph in the Inputs list. */
    private static final String[] CONSOLES = {"playstation", "ps5", "ps4", "xbox", "switch", "nintendo"};

    /** One round button. */
    private static final class Control {
        final String key;
        int title, icon;
        View view;
        ImageView glyph;
        GradientDrawable disc;
        int discColor = BUTTON_BG, glyphColor = GLYPH;
        ValueAnimator tint;

        Control(String key, int title, int icon) {
            this.key = key;
            this.title = title;
            this.icon = icon;
        }
    }

    /** One row of an open list. */
    private static final class Row {
        LinearLayout view;
        ImageView icon, check;
        TextView text, value;
        GradientDrawable bg;
        /** The unfocused fill: none for a list row, a faint one for a Sleep Timer cell. */
        int base = ROW_BG;
        View track, fill;
        GradientDrawable trackBg, fillBg;
    }

    private float density, animatorScale;
    private boolean reducedMotion;
    private Config config;
    private AudioManager audio;
    private LinearLayout panel, grid, module;
    private TextView title, status;
    private final List<Control> controls = new ArrayList<>();
    /** The button whose list is open, or null. */
    private Control moduleOwner;
    private Control sound, picture, timer;
    private boolean ethernet, closing;
    private Row volumeRow, muteRow;

    /** @param context a context in the launcher's language (LauncherLocale) with a theme, for the views */
    ControlCenter(Context context, Host host) {
        this.ctx = context;
        this.host = host;
        root = new FrameLayout(ctx) {
            @Override
            public boolean dispatchKeyEvent(KeyEvent event) {
                keepOpen();
                return handleKey(event) || super.dispatchKeyEvent(event) || UiSounds.navigate(this, event);
            }
        };
        UiFont.install(ctx, LayoutInflater.from(ctx));
        LayoutInflater.from(ctx).inflate(R.layout.activity_control_center, root, true);
        density = ctx.getResources().getDisplayMetrics().density;
        animatorScale = Settings.Global.getFloat(ctx.getContentResolver(), Settings.Global.ANIMATOR_DURATION_SCALE, 1f);
        config = Config.load(ctx);
        UiSounds.init(ctx, config.uiSounds);
        reducedMotion = config.reducedMotion;
        audio = ctx.getSystemService(AudioManager.class);

        panel = root.findViewById(R.id.panel);
        // real_time_motion: this can be the first window of the process (the key helper's overlay), so set it here too.
        if (config.realTimeMotion) panel.post(() -> Motion.realTime(ctx));
        // liquid_glass: over Home the panel looks through to the wallpaper; over an app, a tinted glass.
        if (config.liquidGlass) {
            LiquidGlass.install(panel, 30 * density, true, MainActivity.homeInFront());
        }
        grid = root.findViewById(R.id.ccGrid);
        module = root.findViewById(R.id.ccModule);
        title = root.findViewById(R.id.ccTitle);
        status = root.findViewById(R.id.ccStatus);
        root.findViewById(R.id.scrim).setOnClickListener(v -> close());
        panel.setOnTouchListener((v, e) -> true);   // a tap on the glass is not a tap outside it

        ClockFormat.apply(panel, config.clockFormat);
        Locale locale = ctx.getResources().getConfiguration().getLocales().get(0);
        ((TextView) root.findViewById(R.id.ccDate)).setText(
                DateFormat.format(DateFormat.getBestDateTimePattern(locale, "MMMMdEEEE"), new Date()));

        buildControls();
        if (!controls.isEmpty()) controls.get(0).view.requestFocus();
        panel.post(this::enter);   // runs once the host has attached the panel
        keepOpen();
    }

    /** Left alone this long, the panel closes itself, before Home's screen saver could start under it. */
    private static final long IDLE_CLOSE_MS = 2 * 60 * 1000L;
    private final Handler idle = new Handler(Looper.getMainLooper());
    private final Runnable idleClose = this::close;

    private void keepOpen() {
        idle.removeCallbacks(idleClose);
        if (!closing) idle.postDelayed(idleClose, IDLE_CLOSE_MS);
    }

    View view() {
        return root;
    }

    /** The first button, for a host whose window gets focus after the panel was built. */
    void focusFirst() {
        if (!controls.isEmpty() && moduleOwner == null) controls.get(0).view.requestFocus();
    }

    // ---- the buttons ----------------------------------------------------------------------------------------

    private void buildControls() {
        String net = networkStatus();   // sets ethernet first: the button's name and glyph follow it
        controls.add(new Control("inputs", R.string.cc_inputs, R.drawable.ic_input));
        sound = new Control("sound", R.string.cc_sound, muted() ? R.drawable.ic_speaker_off : R.drawable.ic_speaker);
        controls.add(sound);
        if (PictureModes.available(ctx)) {
            picture = new Control("picture", R.string.cc_picture, R.drawable.ic_picture_mode);
            controls.add(picture);
        }
        controls.add(new Control("network", ethernet ? R.string.cc_ethernet : R.string.cc_wifi,
                ethernet ? R.drawable.ic_ethernet : R.drawable.ic_wifi));
        controls.add(new Control("saver", R.string.cc_saver, R.drawable.ic_screensaver));
        if (HomeKeyService.running != null) {
            controls.add(new Control("sleep", R.string.cc_sleep, R.drawable.ic_power));
            timer = new Control("timer", R.string.cc_timer, R.drawable.ic_timer);
            controls.add(timer);
        }
        controls.add(new Control("settings", R.string.cc_settings, R.drawable.ic_settings));

        int size = dp(60);
        int inner = Math.round((348 - 52) * density);
        int gap = (inner - COLUMNS * size) / (COLUMNS - 1);
        LinearLayout row = null;
        for (int i = 0; i < controls.size(); i++) {
            if (i % COLUMNS == 0) {
                row = new LinearLayout(ctx);
                row.setOrientation(LinearLayout.HORIZONTAL);
                // a short last row sits under the right end, toward the screen edge the panel hangs from
                row.setGravity(Gravity.END);
                row.setClipChildren(false);
                row.setClipToPadding(false);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                if (i > 0) lp.topMargin = dp(16);
                grid.addView(row, lp);
            }
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(size, size);
            if (i % COLUMNS != 0) lp.setMarginStart(gap);
            row.addView(makeButton(controls.get(i)), lp);
        }
        if (!net.isEmpty()) networkLabel = net;
    }

    /** The network line, worked out once while the panel opens. */
    private String networkLabel = "";

    private View makeButton(Control c) {
        FrameLayout b = new FrameLayout(ctx);
        c.disc = new GradientDrawable();
        c.disc.setShape(GradientDrawable.OVAL);
        c.disc.setColor(BUTTON_BG);
        b.setBackground(c.disc);
        b.setFocusable(true);
        b.setClickable(true);
        b.setContentDescription(ctx.getString(c.title));
        ImageView glyph = new ImageView(ctx);
        glyph.setImageResource(c.icon);
        glyph.setColorFilter(GLYPH);
        b.addView(glyph, new FrameLayout.LayoutParams(dp(28), dp(28), Gravity.CENTER));
        c.view = b;
        c.glyph = glyph;
        b.setOnFocusChangeListener((v, has) -> focusButton(c, has));
        b.setSoundEffectsEnabled(!UiSounds.enabled());
        b.setOnClickListener(v -> {
            UiSounds.select();
            select(c);
        });
        return b;
    }

    /** Focused: the disc turns white and the glyph dark, and the button lifts a little, as tvOS does. */
    private void focusButton(Control c, boolean has) {
        int fromDisc = c.discColor, toDisc = has ? BUTTON_BG_FOCUSED : BUTTON_BG;
        int fromGlyph = c.glyphColor, toGlyph = has ? GLYPH_FOCUSED : GLYPH;
        if (c.tint != null) c.tint.cancel();
        ArgbEvaluator argb = new ArgbEvaluator();
        c.tint = ValueAnimator.ofFloat(0f, 1f);
        c.tint.setDuration(ms(160));
        c.tint.addUpdateListener(a -> {
            float f = (float) a.getAnimatedValue();
            c.discColor = (int) argb.evaluate(f, fromDisc, toDisc);
            c.glyphColor = (int) argb.evaluate(f, fromGlyph, toGlyph);
            c.disc.setColor(c.discColor);
            c.glyph.setColorFilter(c.glyphColor);
        });
        c.tint.start();
        c.view.animate().scaleX(has ? 1.1f : 1f).scaleY(has ? 1.1f : 1f).translationZ(has ? dp(10) : 0)
                .setDuration(ms(200)).setInterpolator(new DecelerateInterpolator(1.6f)).start();
        if (!has) return;
        showCaption(c);
        if (moduleOwner != null && moduleOwner != c) closeModule(false);
    }

    private void showCaption(Control c) {
        title.setText(c.title);
        String line = statusOf(c);
        status.setText(line);
        status.setVisibility(line.isEmpty() ? View.INVISIBLE : View.VISIBLE);
    }

    private String statusOf(Control c) {
        switch (c.key) {
            case "inputs": {
                String name = connectedInputName();
                return name != null ? ctx.getString(R.string.cc_inputs_connected, name) : ctx.getString(R.string.cc_inputs_none);
            }
            case "sound":
                return muted() ? ctx.getString(R.string.cc_muted) : ctx.getString(R.string.cc_volume_level, volume());
            case "picture": {
                int mode = PictureModes.current();
                return mode >= 0 ? PictureModes.name(ctx, mode) : "";
            }
            case "network":
                return networkLabel;
            case "saver": {
                boolean aerial = Aerials.AERIAL.equals(Aerials.kind(ctx)) && !Aerials.clips(ctx).isEmpty();
                return ctx.getString(R.string.cc_saver_now,
                        ctx.getString(aerial ? R.string.center_saver_aerial : R.string.center_saver_clock));
            }
            case "sleep":
                return ctx.getString(R.string.cc_sleep_status);
            case "timer": {
                int left = SleepTimer.remainingMinutes(ctx);
                return left > 0 ? ctx.getString(R.string.cc_timer_left, left) : ctx.getString(R.string.cc_timer_off);
            }
            case "settings":
                // settings_hub: the gear opens every setting, not only the launcher's.
                return ctx.getString(config != null && config.settingsHub
                        ? R.string.cc_settings_hub_status : R.string.cc_settings_status);
            default:
                return "";
        }
    }

    private void select(Control c) {
        switch (c.key) {
            case "inputs":
            case "sound":
            case "picture":
            case "timer":
                toggleModule(c);
                break;
            case "network":
                open(SystemSettings.intent(ctx, Settings.ACTION_WIFI_SETTINGS));
                break;
            case "saver":
                open(Aerials.screensaver(ctx));
                break;
            case "sleep":
                finishNow();
                SleepTimer.sleepNow();
                break;
            case "settings":
                open(new Intent(ctx, MainActivity.class).setAction(MainActivity.ACTION_SETTINGS_CENTER));
                break;
            default:
                break;
        }
    }

    private void open(Intent intent) {
        try {
            ctx.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (ActivityNotFoundException | SecurityException e) {
            Toast.makeText(ctx, R.string.not_available, Toast.LENGTH_SHORT).show();
        }
        finishNow();
    }

    // ---- the lists under the buttons ---------------------------------------------------------------------------

    private void toggleModule(Control c) {
        if (moduleOwner == c) {
            closeModule(true);
            return;
        }
        module.removeAllViews();
        volumeRow = null;
        muteRow = null;
        moduleOwner = c;
        View first;
        switch (c.key) {
            case "inputs":
                first = fillInputs();
                break;
            case "sound":
                first = fillSound();
                break;
            case "picture":
                first = fillPicture();
                break;
            default:
                first = fillTimer();
                break;
        }
        if (first == null) {
            moduleOwner = null;
            return;
        }
        module.setVisibility(View.VISIBLE);
        module.setAlpha(0f);
        module.setTranslationY(-dp(6));
        module.animate().alpha(1f).translationY(0f).setDuration(ms(220))
                .setInterpolator(new DecelerateInterpolator(1.6f)).start();
        first.requestFocus();
    }

    private void closeModule(boolean refocus) {
        Control owner = moduleOwner;
        moduleOwner = null;
        volumeRow = null;
        muteRow = null;
        module.animate().cancel();
        module.removeAllViews();
        module.setVisibility(View.GONE);
        if (refocus && owner != null) owner.view.requestFocus();
    }

    private Row makeRow(int icon, CharSequence text, CharSequence value, boolean checked, Runnable action) {
        Row r = new Row();
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(46));
        row.setPaddingRelative(dp(12), dp(8), dp(14), dp(8));
        r.bg = new GradientDrawable();
        r.bg.setCornerRadius(dp(14));
        r.bg.setColor(ROW_BG);
        row.setBackground(r.bg);
        row.setFocusable(true);
        row.setClickable(true);
        if (icon != 0) {
            r.icon = new ImageView(ctx);
            r.icon.setImageResource(icon);
            r.icon.setColorFilter(TEXT);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(22), dp(22));
            lp.setMarginEnd(dp(12));
            row.addView(r.icon, lp);
        }
        r.text = label(15, R.string.font_medium, TEXT);
        r.text.setText(text);
        row.addView(r.text, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        r.value = label(13, R.string.font_regular, VALUE);
        r.value.setText(value);
        r.value.setVisibility(TextUtils.isEmpty(value) ? View.GONE : View.VISIBLE);
        LinearLayout.LayoutParams vp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        vp.setMarginStart(dp(10));
        row.addView(r.value, vp);
        r.check = new ImageView(ctx);
        r.check.setImageResource(R.drawable.ic_check);
        r.check.setColorFilter(TEXT);
        r.check.setVisibility(checked ? View.VISIBLE : View.GONE);
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(dp(18), dp(18));
        cp.setMarginStart(dp(10));
        row.addView(r.check, cp);
        r.view = row;
        row.setOnFocusChangeListener((v, has) -> paintRow(r, has));
        row.setSoundEffectsEnabled(!UiSounds.enabled());
        if (action != null) row.setOnClickListener(v -> {
            UiSounds.select();
            action.run();
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        if (module.getChildCount() > 0) lp.topMargin = dp(2);
        module.addView(row, lp);
        return r;
    }

    private void paintRow(Row r, boolean has) {
        r.bg.setColor(has ? ROW_BG_FOCUSED : r.base);
        r.text.setTextColor(has ? TEXT_FOCUSED : TEXT);
        r.value.setTextColor(has ? VALUE_FOCUSED : VALUE);
        if (r.icon != null) r.icon.setColorFilter(has ? TEXT_FOCUSED : TEXT);
        r.check.setColorFilter(has ? TEXT_FOCUSED : TEXT);
        if (r.trackBg != null) {
            r.trackBg.setColor(has ? TRACK_FOCUSED : TRACK);
            r.fillBg.setColor(has ? TEXT_FOCUSED : TEXT);
        }
        r.view.animate().scaleX(has ? 1.03f : 1f).scaleY(has ? 1.03f : 1f).translationZ(has ? dp(6) : 0)
                .setDuration(ms(160)).setInterpolator(new DecelerateInterpolator(1.6f)).start();
    }

    private TextView label(int sp, int font, int color) {
        TextView t = new TextView(ctx);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTypeface(UiFont.get(ctx, font));
        t.setTextColor(color);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        return t;
    }

    // Inputs: the ports Home's Inputs menu lists, named the same way, a console's name with a controller glyph.

    /** One port, or the HDMI-CEC device on it, as Home's Inputs menu names them. */
    private static final class Port {
        String id, name, port;
        boolean hdmi, connected;
    }

    private List<Port> ports() {
        List<Port> out = new ArrayList<>();
        TvInputManager tim = ctx.getSystemService(TvInputManager.class);
        if (tim == null) return out;
        List<TvInputInfo> inputs;
        try {
            inputs = new ArrayList<>(tim.getTvInputList());
        } catch (RuntimeException e) {
            return out;
        }
        Collections.sort(inputs, (a, b) -> {
            boolean ha = a.getType() == TvInputInfo.TYPE_HDMI, hb = b.getType() == TvInputInfo.TYPE_HDMI;
            if (ha != hb) return ha ? -1 : 1;
            return String.valueOf(a.loadLabel(ctx)).compareToIgnoreCase(String.valueOf(b.loadLabel(ctx)));
        });
        Set<String> ids = new HashSet<>();
        for (TvInputInfo info : inputs) ids.add(info.getId());
        Map<String, List<TvInputInfo>> cec = new HashMap<>();
        for (TvInputInfo info : inputs) {
            String parent = info.getParentId();
            if (parent == null || !ids.contains(parent) || !info.isPassthroughInput() || info.isHidden(ctx)) continue;
            List<TvInputInfo> onPort = cec.get(parent);
            if (onPort == null) cec.put(parent, onPort = new ArrayList<>());
            onPort.add(info);
        }
        for (TvInputInfo info : inputs) {
            if (!info.isPassthroughInput() || info.isHidden(ctx)) continue;
            if (InputPrefs.hidden(ctx, info.getId())) continue;
            if (Integer.valueOf(-1).equals(InputSources.mapped(config.inputSources, info.getId()))) continue;
            if (info.getParentId() != null && ids.contains(info.getParentId())) continue;
            CharSequence l = info.loadLabel(ctx);
            String label = l == null ? info.getId() : l.toString();
            boolean hdmi = info.getType() == TvInputInfo.TYPE_HDMI;
            if (hdmi && !label.toUpperCase(Locale.ROOT).contains("HDMI")) label = "HDMI " + label;
            String own = InputPrefs.label(ctx, info.getId());
            CharSequence custom = own != null ? own : InputNames.tidy(info.loadCustomLabel(ctx));
            boolean named = custom != null && custom.length() > 0 && !custom.toString().equals(label);
            List<TvInputInfo> devices = cec.get(info.getId());
            if (devices != null) {
                for (TvInputInfo device : devices) {
                    CharSequence name = own != null ? own : InputNames.tidy(device.loadCustomLabel(ctx));
                    if (name == null || name.length() == 0) name = named ? custom : device.loadLabel(ctx);
                    Port p = new Port();
                    p.id = device.getId();
                    p.hdmi = hdmi;
                    p.name = name == null || name.length() == 0 ? label : name.toString();
                    p.port = p.name.equals(label) ? "" : label;
                    p.connected = state(tim, p.id) == TvInputManager.INPUT_STATE_CONNECTED;
                    out.add(p);
                }
                continue;
            }
            Port p = new Port();
            p.id = info.getId();
            p.hdmi = hdmi;
            p.name = named ? custom.toString() : label;
            p.port = named ? label : "";
            // AV jacks have no hotplug detection, so only HDMI ports say "connected".
            p.connected = hdmi && state(tim, p.id) == TvInputManager.INPUT_STATE_CONNECTED;
            out.add(p);
        }
        return out;
    }

    private static int state(TvInputManager tim, String id) {
        try {
            return tim.getInputState(id);
        } catch (RuntimeException e) {
            return -1;
        }
    }

    private String connectedInputName() {
        for (Port p : ports()) if (p.connected) return p.name;
        return null;
    }

    private View fillInputs() {
        View first = null;
        for (Port p : ports()) {
            String value = p.port;
            if (p.connected) {
                value = value.isEmpty() ? ctx.getString(R.string.cc_connected)
                        : value + " · " + ctx.getString(R.string.cc_connected);
            }
            final String id = p.id;
            Row r = makeRow(isConsole(p.name) ? R.drawable.ic_gamepad : p.hdmi ? R.drawable.ic_input : R.drawable.ic_av,
                    p.name, value, false, () -> switchInput(id));
            if (first == null) first = r.view;
        }
        return first;
    }

    private static boolean isConsole(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        for (String console : CONSOLES) if (n.contains(console)) return true;
        return false;
    }

    /** Xiaomi's route first (input_action with the port's source number), as Home does; Home's own path otherwise. */
    private void switchInput(String id) {
        String sourceId = id;
        TvInputManager tim = ctx.getSystemService(TvInputManager.class);
        try {
            TvInputInfo info = tim != null ? tim.getTvInputInfo(id) : null;
            if (info != null && info.getParentId() != null) sourceId = info.getParentId();
        } catch (RuntimeException ignored) {
        }
        Integer source = InputSources.mapped(config.inputSources, sourceId);
        if (source != null && source >= 0 && !config.inputAction.isEmpty()) {
            ComponentName component = InputSources.isComponent(config.inputAction)
                    ? ComponentName.unflattenFromString(config.inputAction) : null;
            Intent intent = component != null ? new Intent().setComponent(component) : new Intent(config.inputAction);
            try {
                ctx.startActivity(intent.putExtra("input", source.intValue()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                finishNow();
                return;
            } catch (ActivityNotFoundException | SecurityException ignored) {
                // Home's route below knows the other ways
            }
        }
        open(new Intent(ctx, MainActivity.class).setAction(MainActivity.ACTION_OPEN_INPUT)
                .putExtra(MainActivity.EXTRA_INPUT_ID, id));
    }

    // Sound: volume with Left and Right, mute, and the TV's sound settings.

    private int volume() {
        return audio == null ? 0 : audio.getStreamVolume(AudioManager.STREAM_MUSIC);
    }

    private boolean muted() {
        return audio != null && audio.isStreamMute(AudioManager.STREAM_MUSIC);
    }

    private View fillSound() {
        volumeRow = makeRow(R.drawable.ic_speaker, ctx.getString(R.string.cc_volume), "", false, null);
        Row r = volumeRow;
        FrameLayout track = new FrameLayout(ctx);
        r.trackBg = new GradientDrawable();
        r.trackBg.setCornerRadius(dp(3));
        r.trackBg.setColor(TRACK);
        track.setBackground(r.trackBg);
        r.fill = new View(ctx);
        r.fillBg = new GradientDrawable();
        r.fillBg.setCornerRadius(dp(3));
        r.fillBg.setColor(TEXT);
        r.fill.setBackground(r.fillBg);
        track.addView(r.fill, new FrameLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT));
        r.track = track;
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(dp(96), dp(6));
        tp.setMarginStart(dp(10));
        r.view.addView(track, r.view.indexOfChild(r.value), tp);
        r.value.setVisibility(View.VISIBLE);
        r.value.setMinWidth(dp(22));
        r.value.setGravity(Gravity.END);
        r.view.setOnKeyListener((v, code, e) -> {
            if (code != KeyEvent.KEYCODE_DPAD_LEFT && code != KeyEvent.KEYCODE_DPAD_RIGHT) return false;
            if (e.getAction() == KeyEvent.ACTION_DOWN) stepVolume(code == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : -1);
            return true;
        });
        muteRow = makeRow(R.drawable.ic_speaker_off, ctx.getString(R.string.cc_mute), "", muted(), this::toggleMute);
        makeRow(R.drawable.ic_settings, ctx.getString(R.string.cc_sound_settings), "", false,
                () -> open(SystemSettings.intent(ctx, Settings.ACTION_SOUND_SETTINGS)));
        refreshSound();
        return volumeRow.view;
    }

    private void stepVolume(int step) {
        if (audio == null) return;
        int max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
        int to = Math.max(0, Math.min(max, volume() + step));
        if (muted() && step > 0) audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0);
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, to, 0);
        refreshSound();
    }

    private void toggleMute() {
        if (audio == null) return;
        audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_TOGGLE_MUTE, 0);
        refreshSound();
    }

    private void refreshSound() {
        boolean muted = muted();
        int vol = volume();
        int max = audio == null ? 1 : Math.max(1, audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC));
        if (volumeRow != null) {
            volumeRow.value.setText(NumberFormat.getIntegerInstance().format(vol));
            ViewGroup.LayoutParams lp = volumeRow.fill.getLayoutParams();
            lp.width = muted ? 0 : Math.round(dp(96) * vol / (float) max);
            volumeRow.fill.setLayoutParams(lp);
        }
        if (muteRow != null) muteRow.check.setVisibility(muted ? View.VISIBLE : View.GONE);
        int icon = muted ? R.drawable.ic_speaker_off : R.drawable.ic_speaker;
        if (sound.icon != icon) {
            sound.icon = icon;
            sound.glyph.setImageResource(icon);
        }
        if (moduleOwner == sound) showCaption(sound);
    }

    // Sleep Timer: Off, then a quarter of an hour to two hours, two to a row so the panel stays on screen; the
    // running choice (or Off) is ticked and focused.

    private View fillTimer() {
        int chosen = SleepTimer.remainingMs(ctx) > 0 ? SleepTimer.chosenMinutes(ctx) : 0;
        int[] options = new int[SleepTimer.MINUTES.length + 1];
        System.arraycopy(SleepTimer.MINUTES, 0, options, 1, SleepTimer.MINUTES.length);
        View first = null, focus = null;
        LinearLayout pair = null;
        for (int i = 0; i < options.length; i++) {
            final int minutes = options[i];
            Row r = makeRow(0, minutes == 0 ? ctx.getString(R.string.cc_timer_off) : duration(minutes), "",
                    minutes == chosen, () -> {
                        if (minutes == 0) SleepTimer.cancel(ctx);
                        else SleepTimer.set(ctx, minutes);
                        closeModule(true);
                        showCaption(timer);
                    });
            pair = placeCell(r, i, 2, pair);
            if (first == null) first = r.view;
            if (minutes == chosen) focus = r.view;
        }
        return focus != null ? focus : first;
    }

    /**
     * Moves a row just made into a grid of cells, {@code columns} across: the Sleep Timer's and Picture's options, a
     * plain list of which would run off the bottom of the screen. Returns the grid row the cell went into.
     */
    private LinearLayout placeCell(Row r, int index, int columns, LinearLayout line) {
        module.removeView(r.view);
        r.base = CELL_BG;
        r.bg.setColor(CELL_BG);
        if (index % columns == 0) {
            line = new LinearLayout(ctx);
            line.setOrientation(LinearLayout.HORIZONTAL);
            line.setClipChildren(false);
            line.setClipToPadding(false);
            LinearLayout.LayoutParams pp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (index > 0) pp.topMargin = dp(8);
            module.addView(line, pp);
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        if (index % columns != 0) lp.setMarginStart(dp(8));
        line.addView(r.view, lp);
        return line;
    }

    // Picture: the TV's picture modes for what is on screen, and Xiaomi's full picture menu (PictureModes).

    private View fillPicture() {
        int current = PictureModes.current();
        final int[] modes = PictureModes.offered();
        final Row[] cells = new Row[modes.length];
        // the modes and "More Settings" as cells: three rows of two fit under the buttons, more go three across
        int columns = modes.length + 1 > 6 ? 3 : 2;
        View first = null, focus = null;
        LinearLayout line = null;
        for (int i = 0; i < modes.length; i++) {
            final int mode = modes[i];
            Row r = makeRow(0, PictureModes.name(ctx, mode), "", mode == current, () -> pickPicture(mode, modes, cells));
            cells[i] = r;
            line = placeCell(r, i, columns, line);
            if (first == null) first = r.view;
            if (mode == current) focus = r.view;
        }
        Row more = makeRow(R.drawable.ic_settings, ctx.getString(R.string.cc_picture_more), "", false, () -> {
            finishNow();
            try {
                PictureModes.openMenu(ctx);
            } catch (RuntimeException refused) {
                Toast.makeText(ctx, R.string.not_available, Toast.LENGTH_SHORT).show();
            }
        });
        placeCell(more, modes.length, columns, line);
        return focus != null ? focus : first;
    }

    /** Switches the mode and stays open, so the next mode can be tried on the same picture. */
    private void pickPicture(int mode, int[] modes, Row[] cells) {
        try {
            PictureModes.set(ctx, mode);
        } catch (RuntimeException refused) {
            Toast.makeText(ctx, R.string.not_available, Toast.LENGTH_SHORT).show();
            return;
        }
        for (int i = 0; i < modes.length; i++) cells[i].check.setVisibility(modes[i] == mode ? View.VISIBLE : View.GONE);
        // the switch lands a moment later, in Xiaomi's settings app: name the mode picked rather than read it back
        status.setText(PictureModes.name(ctx, mode));
        status.setVisibility(View.VISIBLE);
    }

    private String duration(int minutes) {
        if (minutes < 60) return ctx.getString(R.string.cc_minutes, minutes);
        if (minutes == 60) return ctx.getString(R.string.cc_hour_one);
        NumberFormat f = NumberFormat.getNumberInstance();
        f.setMaximumFractionDigits(1);
        return ctx.getString(R.string.cc_hours, f.format(minutes / 60.0));
    }

    // Network: Wi-Fi or Ethernet, and whether it reaches the internet. The network name needs the location
    // permission (pm grant); without it the line just says connected.

    private String networkStatus() {
        try {
            ConnectivityManager cm = ctx.getSystemService(ConnectivityManager.class);
            Network n = cm != null ? cm.getActiveNetwork() : null;
            NetworkCapabilities caps = n != null ? cm.getNetworkCapabilities(n) : null;
            if (caps == null || !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
                return ctx.getString(R.string.cc_network_offline);
            }
            ethernet = caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET);
            boolean validated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
            String state = ctx.getString(validated ? R.string.cc_network_connected : R.string.cc_network_no_internet);
            if (!ethernet && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                WifiManager wm = ctx.getApplicationContext().getSystemService(WifiManager.class);
                WifiInfo info = wm != null ? wm.getConnectionInfo() : null;
                String ssid = info != null ? info.getSSID() : null;
                if (ssid != null) {
                    ssid = ssid.replace("\"", "").trim();
                    if (!ssid.isEmpty() && !ssid.contains("unknown") && !ssid.equals("0x")) {
                        return validated ? ssid : ssid + " · " + state;
                    }
                }
            }
            return state;
        } catch (RuntimeException e) {
            return "";
        }
    }

    // ---- opening and closing ---------------------------------------------------------------------------------

    /** Drops in from the top right corner, a touch larger as it settles. */
    private void enter() {
        panel.setPivotX(panel.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL ? 0 : panel.getWidth());
        panel.setPivotY(0f);
        panel.setScaleX(0.92f);
        panel.setScaleY(0.92f);
        panel.setTranslationY(-dp(10));
        panel.animate().alpha(1f).scaleX(1f).scaleY(1f).translationY(0f).setDuration(ms(340))
                .setInterpolator(new DecelerateInterpolator(2.2f)).start();
    }

    /** Lifts away, then the host takes the panel down. */
    void close() {
        if (closing) return;
        closing = true;
        panel.animate().alpha(0f).scaleX(0.96f).scaleY(0.96f).translationY(-dp(6)).setDuration(ms(170))
                .setInterpolator(new AccelerateInterpolator(1.4f)).withEndAction(this::finishNow).start();
    }

    /** At once: before an action opens something else, or when the host is told to go. */
    private void finishNow() {
        closing = true;
        idle.removeCallbacks(idleClose);
        host.dismiss();
    }

    /** Back closes an open list first, then the panel. */
    private boolean handleKey(KeyEvent event) {
        int code = event.getKeyCode();
        if (code != KeyEvent.KEYCODE_BACK && code != KeyEvent.KEYCODE_ESCAPE) return false;
        if (event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled()) {
            if (moduleOwner != null) closeModule(true);
            else close();
        }
        return true;
    }

    private int dp(float v) {
        return Math.round(v * density);
    }

    /** Animation time that lasts `real` ms on screen: this firmware runs animators at half time
     *  (animator_duration_scale 0.5), which would make the panel snap. Reduced motion keeps it short. */
    private long ms(long real) {
        // The process's own scale where Android tells it: real_time_motion may have put it back to 1 already.
        float scale = android.os.Build.VERSION.SDK_INT >= 33 ? android.animation.ValueAnimator.getDurationScale()
                : animatorScale;
        if (scale <= 0f) return 0;
        long wanted = reducedMotion ? Math.min(real, Motion.REDUCED_MS) : real;
        return (long) (wanted / scale);
    }
}

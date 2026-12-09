package com.gathin.tvhome;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Point;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.media.tv.TvInputInfo;
import android.media.tv.TvInputManager;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.text.Layout;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ImageSpan;
import android.widget.TextView;

import java.net.Inet4Address;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * home_status: a quiet line under the status pill with the network and the device on an HDMI input, after Neon's
 * second version. Only public APIs: ConnectivityManager and WifiManager for the network (the name of a Wi-Fi network
 * needs the location permission, so without it the line says "Wi-Fi"), TvInputManager for whether something is
 * plugged in and switched on behind an HDMI port, and the names the owner gave the inputs (InputPrefs) or the device
 * gave over HDMI-CEC. It is read while Home is in front and kept current by the system's callbacks, never polled.
 */
final class HomeStatus {
    /** What the line knows. */
    static final class Snapshot {
        boolean online, wifi, ethernet, validated;
        /** 0..3 lit arcs, or -1 when unknown. */
        int bars = -1;
        int rssi, frequencyMhz, linkMbps, standard;
        String ssid, ip;
        /** The default route's gateway and the first DNS server, for the settings page's network box. */
        String gateway, dns;
        /** The device behind an HDMI port that is connected (or in standby), its name, and whether it is on. */
        String hdmiName;
        boolean hdmiOn;
    }

    private HomeStatus() {
    }

    @SuppressWarnings("deprecation")
    static Snapshot read(Context ctx, Config cfg) {
        Snapshot s = new Snapshot();
        try {
            ConnectivityManager cm = ctx.getSystemService(ConnectivityManager.class);
            Network n = cm == null ? null : cm.getActiveNetwork();
            NetworkCapabilities caps = n == null ? null : cm.getNetworkCapabilities(n);
            if (caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
                s.online = true;
                s.validated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
                s.ethernet = caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET);
                s.wifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI);
                LinkProperties link = cm.getLinkProperties(n);
                if (link != null) {
                    for (LinkAddress a : link.getLinkAddresses()) {
                        if (a.getAddress() instanceof Inet4Address) {
                            s.ip = a.getAddress().getHostAddress();
                            break;
                        }
                    }
                    for (android.net.RouteInfo r : link.getRoutes()) {
                        if (r.isDefaultRoute() && r.getGateway() instanceof Inet4Address) {
                            s.gateway = r.getGateway().getHostAddress();
                            break;
                        }
                    }
                    if (!link.getDnsServers().isEmpty()) s.dns = link.getDnsServers().get(0).getHostAddress();
                }
            }
            if (s.wifi) {
                WifiManager wm = ctx.getApplicationContext().getSystemService(WifiManager.class);
                WifiInfo info = wm == null ? null : wm.getConnectionInfo();
                if (info != null) {
                    s.rssi = info.getRssi();
                    s.frequencyMhz = info.getFrequency();
                    s.linkMbps = info.getLinkSpeed();
                    if (Build.VERSION.SDK_INT >= 30) s.standard = info.getWifiStandard();
                    String ssid = info.getSSID();
                    if (ssid != null) {
                        ssid = ssid.replace("\"", "").trim();
                        // Without the location permission Android hands out "<unknown ssid>".
                        if (!ssid.isEmpty() && !ssid.contains("unknown ssid") && !"0x".equals(ssid)) s.ssid = ssid;
                    }
                    if (Build.VERSION.SDK_INT >= 30 && wm.getMaxSignalLevel() > 0) {
                        s.bars = Math.round(wm.calculateSignalLevel(s.rssi) * 3f / wm.getMaxSignalLevel());
                    } else {
                        s.bars = s.rssi >= -60 ? 3 : s.rssi >= -70 ? 2 : s.rssi >= -80 ? 1 : 0;
                    }
                }
            }
        } catch (RuntimeException ignored) {
            // A network service that won't answer leaves the line without its network part.
        }
        readHdmi(ctx, cfg, s);
        return s;
    }

    /** The first HDMI port with a device that is on (or else in standby): its owner-given or CEC name, or the port's. */
    private static void readHdmi(Context ctx, Config cfg, Snapshot s) {
        TvInputManager tim = ctx.getSystemService(TvInputManager.class);
        if (tim == null) return;
        List<TvInputInfo> inputs;
        try {
            inputs = new ArrayList<>(tim.getTvInputList());
        } catch (RuntimeException e) {
            return;
        }
        Set<String> ids = new HashSet<>();
        for (TvInputInfo info : inputs) ids.add(info.getId());
        String standby = null;
        for (TvInputInfo info : inputs) {
            if (info.getType() != TvInputInfo.TYPE_HDMI || !info.isPassthroughInput()) continue;
            // A CEC device (a child of its port) is looked at through its port, below.
            if (info.getParentId() != null && ids.contains(info.getParentId())) continue;
            if (info.isHidden(ctx) || InputPrefs.hidden(ctx, info.getId())) continue;
            if (Integer.valueOf(-1).equals(InputSources.mapped(cfg.inputSources, info.getId()))) continue;
            int state = state(tim, info.getId());
            String name = InputPrefs.label(ctx, info.getId());
            for (TvInputInfo child : inputs) {
                if (!info.getId().equals(child.getParentId())) continue;
                int childState = state(tim, child.getId());
                if (childState == TvInputManager.INPUT_STATE_CONNECTED
                        || state != TvInputManager.INPUT_STATE_CONNECTED && childState == TvInputManager.INPUT_STATE_CONNECTED_STANDBY) {
                    state = childState;
                }
                if (name == null) {
                    String cec = InputNames.tidy(child.loadCustomLabel(ctx));
                    if (cec == null || cec.isEmpty()) cec = InputNames.tidy(child.loadLabel(ctx));
                    if (cec != null && !cec.isEmpty()) name = cec;
                }
            }
            if (name == null) {
                String custom = InputNames.tidy(info.loadCustomLabel(ctx));
                CharSequence label = info.loadLabel(ctx);
                name = custom != null && !custom.isEmpty() ? custom : label == null ? info.getId() : label.toString();
            }
            if (state == TvInputManager.INPUT_STATE_CONNECTED) {
                s.hdmiName = name;
                s.hdmiOn = true;
                return;
            }
            if (state == TvInputManager.INPUT_STATE_CONNECTED_STANDBY && standby == null) standby = name;
        }
        s.hdmiName = standby;
    }

    private static int state(TvInputManager tim, String id) {
        try {
            return tim.getInputState(id);
        } catch (RuntimeException e) {
            return TvInputManager.INPUT_STATE_DISCONNECTED;
        }
    }

    static String band(int mhz) {
        if (mhz >= 2400 && mhz < 2500) return "2.4 GHz";
        if (mhz >= 4900 && mhz < 5925) return "5 GHz";
        if (mhz >= 5925 && mhz < 7200) return "6 GHz";
        return null;
    }

    /** The channel number of a 2.4, 5 or 6 GHz frequency, or 0. */
    static int channel(int mhz) {
        if (mhz == 2484) return 14;
        if (mhz >= 2412 && mhz < 2484) return (mhz - 2407) / 5;
        if (mhz >= 5000 && mhz < 5925) return (mhz - 5000) / 5;
        if (mhz >= 5955 && mhz < 7200) return (mhz - 5950) / 5;
        return 0;
    }

    /** WifiInfo.getWifiStandard as the Wi-Fi Alliance's names: 11n is Wi-Fi 4, 11ac 5, 11ax 6, 11be 7. */
    static String standard(int standard) {
        switch (standard) {
            case 4: return "Wi‑Fi 4";
            case 5: return "Wi‑Fi 5";
            case 6: return "Wi‑Fi 6";
            case 8: return "Wi‑Fi 7";
            default: return null;
        }
    }

    /**
     * The line: each field in home_status_fields that has something to say, a dot between them. "wifi" names the
     * network (or says Wi-Fi, Ethernet or offline), "signal" draws the bars, "band", "standard", "speed" and "ip"
     * add those, "hdmi" the connected device.
     */
    static CharSequence render(Context ctx, Snapshot s, List<String> fields, float textPx) {
        SpannableStringBuilder out = new SpannableStringBuilder();
        boolean netShown = false;
        for (String field : fields) {
            int start = out.length();
            switch (field) {
                case "wifi":
                case "signal":
                    if (netShown) break;
                    netShown = true;
                    if (!s.online) {
                        icon(out, new WifiGlyph(textPx, 0, true), textPx);
                        out.append(ctx.getString(R.string.offline));
                    } else if (s.ethernet) {
                        icon(out, tinted(ctx, R.drawable.ic_ethernet, textPx), textPx);
                        out.append(ctx.getString(R.string.ethernet));
                    } else {
                        if (fields.contains("signal") && s.bars >= 0) icon(out, new WifiGlyph(textPx, s.bars, false), textPx);
                        if (fields.contains("wifi")) {
                            out.append(s.ssid != null ? s.ssid : ctx.getString(R.string.wifi));
                        } else {
                            out.append(ctx.getString(s.bars >= 3 ? R.string.status_signal_strong
                                    : s.bars == 2 ? R.string.status_signal_good : R.string.status_signal_weak));
                        }
                        if (!s.validated) out.append(' ').append(ctx.getString(R.string.status_no_internet));
                    }
                    break;
                case "band":
                    if (s.wifi && band(s.frequencyMhz) != null) out.append(band(s.frequencyMhz));
                    break;
                case "channel":
                    if (s.wifi && channel(s.frequencyMhz) > 0) out.append(ctx.getString(R.string.status_channel, channel(s.frequencyMhz)));
                    break;
                case "standard":
                    if (s.wifi && standard(s.standard) != null) out.append(standard(s.standard));
                    break;
                case "speed":
                    if (s.wifi && s.linkMbps > 0) out.append(String.format(Locale.ROOT, "%d Mbps", s.linkMbps));
                    break;
                case "rssi":
                    if (s.wifi && s.rssi < 0) out.append(String.format(Locale.ROOT, "%d dBm", s.rssi));
                    break;
                case "ip":
                    if (s.online && s.ip != null) out.append(s.ip);
                    break;
                case "hdmi":
                    if (s.hdmiName != null) {
                        icon(out, tinted(ctx, R.drawable.ic_input, textPx), textPx);
                        out.append(ctx.getString(s.hdmiOn ? R.string.cc_inputs_connected : R.string.status_hdmi_standby, s.hdmiName));
                    }
                    break;
                default:
                    break;
            }
            if (out.length() > start && start > 0) {
                out.insert(start, "   ·   ");
            }
        }
        return out;
    }

    private static void icon(SpannableStringBuilder out, Drawable d, float textPx) {
        int size = Math.round(textPx * 1.05f);
        // The Wi-Fi glyph is wider than tall and sizes itself to hold all of its arcs; the other icons are square.
        if (d instanceof WifiGlyph) d.setBounds(0, 0, d.getIntrinsicWidth(), d.getIntrinsicHeight());
        else d.setBounds(0, 0, size, size);
        int at = out.length();
        out.append("￼ ");
        out.setSpan(new ImageSpan(d, Build.VERSION.SDK_INT >= 29 ? ImageSpan.ALIGN_CENTER : ImageSpan.ALIGN_BASELINE),
                at, at + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    }

    /**
     * The top left of a status line's drawn letters and icons within it (white at a quarter or more, so not their
     * black shadow), or null before it has a layout or with nothing drawn: what home_inset lines up.
     */
    static Point ink(TextView line) {
        Layout layout = line.getLayout();
        int w = line.getWidth(), h = line.getHeight();
        if (layout == null || w <= 0 || h <= 0) return null;
        Bitmap bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        try {
            Canvas canvas = new Canvas(bitmap);
            canvas.translate(line.getTotalPaddingLeft(), line.getTotalPaddingTop());
            line.getPaint().setColor(line.getCurrentTextColor());   // as TextView.onDraw sets it
            layout.draw(canvas);
            int[] px = new int[w * h];
            bitmap.getPixels(px, 0, w, 0, 0, w, h);
            int left = w, top = -1;
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < left; x++) {
                    int c = px[y * w + x];
                    if (Color.alpha(c) * Color.red(c) < 0x40 * 0xFF) continue;
                    if (top < 0) top = y;
                    left = x;
                    break;
                }
            }
            return top < 0 ? null : new Point(left, top);
        } finally {
            bitmap.recycle();
        }
    }

    private static Drawable tinted(Context ctx, int res, float textPx) {
        Drawable d = ctx.getDrawable(res).mutate();
        d.setColorFilter(new PorterDuffColorFilter(0xE6FFFFFF, PorterDuff.Mode.SRC_IN));
        return d;
    }

    /**
     * Wi-Fi: a dot and three arcs over a quarter turn, the lit ones white and the rest faint; a slash through them
     * when offline. As tall as the line's capitals and figures, in a stroke about as heavy as its letters, with the
     * dot and the arcs evenly spaced (dot 2 strokes across, gaps 0.9 of a stroke), and sized to hold all of it: the
     * old square box was narrower than the outer arc, so the line cut its ends and its top off.
     */
    static final class WifiGlyph extends Drawable {
        private static final float SIN45 = 0.70710677f;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int bars;
        private final boolean off;
        private final RectF arc = new RectF();
        /** The stroke, the dot's radius and the gap between the parts, in px. */
        private final float stroke, dot, gap;
        private final int width, height;

        WifiGlyph(float textPx, int bars, boolean off) {
            this.bars = bars;
            this.off = off;
            // From the dot's foot to the top of the outer arc: dot 1 + gap 0.9 + three strokes of 1 with two gaps
            // between them + the outer stroke's half = 7.7 strokes. Snapped to half pixels, so the arcs sit on the
            // 1080p grid the TV scales up.
            stroke = Math.max(1.5f, Math.round(textPx * 0.86f / 7.7f * 2f) / 2f);
            dot = stroke;
            gap = stroke * 0.9f;
            float outer = radius(3);
            // Round caps reach half a stroke past the arcs' ends; a pixel of room on each side for the edge's smoothing.
            width = (int) Math.ceil(2f * outer * SIN45 + stroke + 2f);
            height = (int) Math.ceil(outer + stroke / 2f + dot + 2f);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeWidth(stroke);
        }

        /** The centre line of arc {@code i} (1 innermost to 3), from the dot's centre. */
        private float radius(int i) {
            return dot + gap + stroke / 2f + (i - 1) * (stroke + gap);
        }

        @Override
        public int getIntrinsicWidth() {
            return width;
        }

        @Override
        public int getIntrinsicHeight() {
            return height;
        }

        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            float cx = b.exactCenterX(), base = b.bottom - 1f - dot;
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(0xF2FFFFFF);
            canvas.drawCircle(cx, base, dot, paint);
            paint.setStyle(Paint.Style.STROKE);
            for (int i = 1; i <= 3; i++) {
                float r = radius(i);
                arc.set(cx - r, base - r, cx + r, base + r);
                paint.setColor(!off && i <= bars ? 0xF2FFFFFF : 0x4DFFFFFF);
                canvas.drawArc(arc, 225f, 90f, false, paint);
            }
            if (off) {
                paint.setColor(0xF2FFFFFF);
                canvas.drawLine(b.left + 1f + stroke, b.top + 1f + stroke / 2f,
                        b.right - 1f - stroke, b.bottom - 1f - stroke / 2f, paint);
            }
        }

        @Override
        public void setAlpha(int alpha) {
            paint.setAlpha(alpha);
        }

        @Override
        public void setColorFilter(ColorFilter colorFilter) {
            paint.setColorFilter(colorFilter);
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }

    /**
     * Keeps the line current while Home is in front: the network's changes (signal included) and the inputs' state
     * arrive as callbacks, and a burst of them makes one update after a short pause.
     */
    static final class Watcher {
        private final Context ctx;
        private final Runnable changed;
        private final Handler handler = new Handler(Looper.getMainLooper());
        private ConnectivityManager.NetworkCallback network;
        private TvInputManager.TvInputCallback inputs;
        private final Runnable fire;

        Watcher(Context ctx, Runnable changed) {
            this.ctx = ctx.getApplicationContext();
            this.changed = changed;
            this.fire = changed;
        }

        void start() {
            stop();
            ConnectivityManager cm = ctx.getSystemService(ConnectivityManager.class);
            if (cm != null) {
                network = new ConnectivityManager.NetworkCallback() {
                    @Override public void onAvailable(Network n) { soon(); }
                    @Override public void onLost(Network n) { soon(); }
                    @Override public void onCapabilitiesChanged(Network n, NetworkCapabilities c) { soon(); }
                    @Override public void onLinkPropertiesChanged(Network n, LinkProperties p) { soon(); }
                };
                try {
                    cm.registerDefaultNetworkCallback(network, handler);
                } catch (RuntimeException e) {
                    network = null;
                }
            }
            TvInputManager tim = ctx.getSystemService(TvInputManager.class);
            if (tim != null) {
                inputs = new TvInputManager.TvInputCallback() {
                    @Override public void onInputStateChanged(String inputId, int state) { soon(); }
                    @Override public void onInputAdded(String inputId) { soon(); }
                    @Override public void onInputRemoved(String inputId) { soon(); }
                };
                try {
                    tim.registerCallback(inputs, handler);
                } catch (RuntimeException e) {
                    inputs = null;
                }
            }
            // After Home's first frame back: the binder calls of a read would hold it up.
            handler.postDelayed(fire, 250);
        }

        void stop() {
            handler.removeCallbacks(fire);
            if (network != null) {
                try {
                    ctx.getSystemService(ConnectivityManager.class).unregisterNetworkCallback(network);
                } catch (RuntimeException ignored) {
                }
                network = null;
            }
            if (inputs != null) {
                try {
                    ctx.getSystemService(TvInputManager.class).unregisterCallback(inputs);
                } catch (RuntimeException ignored) {
                }
                inputs = null;
            }
        }

        private void soon() {
            handler.removeCallbacks(fire);
            handler.postDelayed(fire, 1500);
        }
    }
}

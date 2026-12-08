package com.gathin.tvhome;

import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.RuntimeShader;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.View;
import android.view.ViewTreeObserver;

/**
 * liquid_glass: a pane of glass as the background of a view, after Apple's Liquid Glass as Glisse (MIT,
 * github.com/0kzh/glisse) measures it in dark mode. Over Home's wallpaper it shows the picture behind it (Backdrop),
 * blurred, saturated 1.5 times and tinted a neutral grey (40, 40, 40 at 62%): a panel frosts it about 16 dp, as regular
 * glass does, so its text reads over anything; a pill only lightly, as the glass of controls. Through a band along its
 * edge, three tenths of its shorter side and 36 dp at most, the glass bends the picture in from as far again, blue a
 * little further than red. Its rim is a fine line of light, 1.2 dp, white at 13% at the very edge: along all four sides,
 * faded out over the top right and bottom left corners (a light from the top left and its reflection), over a 0.5 dp
 * edge line at 8%. When the wallpaper crossfades, the glass fades from the old picture to the new one with it. One AGSL
 * shader on Android 13 and later; elsewhere, and over pictures it cannot see (another app's video), Glisse's dark
 * surface grey as an opaque fill with the same rim.
 *
 * <p>Clear glass (glass_material "clear", Apple's clear variant) does not frost: where nothing but the wallpaper is
 * behind it (the status pill, the weather card, Settings' comparison chips: {@link #overWallpaperOnly}) it shows the
 * picture as sharp as the screen does, so the bend along its edge and the rim are what show it is glass; it darkens the
 * picture a little, more under a panel's text and more where the picture behind is bright (Apple asks for a dimming
 * layer under clear glass over bright content), and barely saturates it. Clear glass over other things (Control Center
 * and the App library over Home's rows, Settings' rail over its frosted page) looks through the light copy, whose blur
 * hides that the glass cannot see what else is behind it.
 */
final class LiquidGlass extends Drawable implements Backdrop.Listener {
    /** Corner radius for a capsule: half the height. */
    static final float CAPSULE = -1f;

    private static final String SHADER =
            "uniform shader backdrop;\n"
            + "uniform shader before;\n"
            + "uniform float blend;\n"
            + "uniform float2 size;\n"
            + "uniform float radius;\n"
            + "uniform float bevel;\n"
            + "uniform float bend;\n"
            + "uniform float useBackdrop;\n"
            + "uniform float4 tint;\n"
            + "uniform float4 solid;\n"
            + "uniform float sat;\n"
            + "uniform float shine;\n"
            + "uniform float rimWidth;\n"
            + "uniform float edgeWidth;\n"
            + "uniform float edge;\n"
            + "half3 look(float2 at) {\n"
            + "  half3 now = backdrop.eval(at).rgb;\n"
            + "  if (blend >= 1.0) { return now; }\n"
            + "  return mix(before.eval(at).rgb, now, half(blend));\n"
            + "}\n"
            + "half4 main(float2 xy) {\n"
            + "  float2 hs = size * 0.5;\n"
            + "  float2 p = xy - hs;\n"
            + "  float2 q = abs(p) - hs + radius;\n"
            + "  float d = length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - radius;\n"
            + "  float cover = clamp(0.5 - d, 0.0, 1.0);\n"
            + "  if (cover <= 0.0) { return half4(0.0); }\n"
            + "  float inside = max(-d, 0.0);\n"
            + "  float2 sg = float2(p.x < 0.0 ? -1.0 : 1.0, p.y < 0.0 ? -1.0 : 1.0);\n"
            + "  float2 n;\n"
            + "  if (q.x > 0.0 && q.y > 0.0) { n = normalize(q) * sg; }\n"
            + "  else { n = q.x > q.y ? float2(sg.x, 0.0) : float2(0.0, sg.y); }\n"
            + "  half3 col;\n"
            + "  half a;\n"
            + "  if (useBackdrop > 0.5) {\n"
            + "    float x = clamp(inside / bevel, 0.0, 1.0);\n"
            + "    if (x < 1.0) {\n"
            + "      float2 off = -n * (bend * (1.0 - sqrt(max((2.0 - x) * x, 0.0))));\n"
            + "      col = half3(look(xy + off * 0.88).r, look(xy + off).g, look(xy + off * 1.12).b);\n"
            + "    } else {\n"
            + "      col = look(xy);\n"
            + "    }\n"
            + "    half l = dot(col, half3(0.2126, 0.7152, 0.0722));\n"
            + "    col = clamp(mix(half3(l), col, half(sat)), 0.0, 1.0);\n"
            + "    col = col * half(1.0 - tint.a) + half3(tint.rgb) * half(tint.a);\n"
            + "    a = 1.0;\n"
            + "  } else {\n"
            + "    col = half3(solid.rgb);\n"
            + "    a = half(solid.a);\n"
            + "  }\n"
            + "  float facing = abs(n.x + n.y);\n"
            + "  float along = inside / (rimWidth * sqrt(max(1.0, facing)));\n"
            + "  float light = along < 1.0 ? shine * pow(min(1.0, facing), 1.5) * (1.0 - pow(along, 1.5)) : 0.0;\n"
            + "  float lined = clamp(min(edgeWidth, inside + 0.5) - max(0.0, inside - 0.5), 0.0, 1.0);\n"
            + "  half L = half(clamp(light + edge * lined * (1.0 - light), 0.0, 1.0));\n"
            + "  half outA = a * (1.0 - L) + L;\n"
            + "  half3 outC = col * a * (1.0 - L) + half3(L);\n"
            + "  return half4(outC, outA) * half(cover);\n"
            + "}\n";

    /** Glisse's dark glass: rgb(40 40 40 / 0.62) over the backdrop. */
    private static final float GREY = 40f / 255f, TINT = 0.62f;
    /**
     * Without a backdrop: Glisse's dark surface, rgb(28 28 31). Glisse lays it over a 30 px blur; this TV cannot blur
     * another window (no ro.surface_flinger.supports_background_blur), and an app's text still read through at 4%, so
     * it is opaque.
     */
    private static final float SURFACE_RG = 28f / 255f, SURFACE_B = 31f / 255f, SURFACE_ALPHA = 1f;
    /** The rim: light at the edge (Glisse's --lg-rim-shine in dark mode), its width, the edge line's width and alpha. */
    private static final float SHINE = 0.13f, RIM_DP = 1.22f, EDGE_DP = 0.5f, EDGE = 0.08f;

    /**
     * glass_material and glass_edge: how much the glass tints and frosts the picture, and how bright its rim and how
     * strong the bend along its edge are. "standard" is Glisse's dark glass, as measured; the others step either way.
     */
    static final class Style {
        final float tint, sat, shine, rim, edge, bend;
        /** The grey the picture is tinted towards: Glisse's dark grey, lighter (milkier) for frosted. */
        final float grey;
        /** No picture through it: Glisse's surface grey with the rim, as over another app. */
        final boolean solid;
        /** Clear: no frost; the sharp picture where only the wallpaper is behind the glass. */
        final boolean clear;
        /** The tint under a panel, which carries text: clear glass darkens a little more there. */
        final float panelTint;

        Style(float tint, float sat, boolean solid, float shine, float rim, float edge, float bend) {
            this(tint, sat, GREY, solid, false, shine, rim, edge, bend);
        }

        Style(float tint, float sat, float grey, boolean solid, boolean clear, float shine, float rim, float edge,
              float bend) {
            this.grey = grey;
            this.tint = tint;
            this.sat = sat;
            this.solid = solid;
            this.clear = clear;
            this.panelTint = clear ? tint + CLEAR_PANEL_DIM : tint;
            this.shine = shine;
            this.rim = rim;
            this.edge = edge;
            this.bend = bend;
        }

        static Style of(String material, String edge) {
            float tint, sat, grey = GREY;
            boolean solid = false, clear = false;
            switch (material == null ? "" : material) {
                case "clear": tint = CLEAR_TINT; sat = 1.1f; clear = true; break;
                case "frosted": tint = 0.72f; sat = 1.0f; grey = 0.34f; break;   // milky: lighter and greyer
                case "solid": tint = 0f; sat = 1f; solid = true; break;
                default: tint = TINT; sat = 1.5f; break;
            }
            switch (edge == null ? "" : edge) {
                case "none": return new Style(tint, sat, grey, solid, clear, 0f, 0f, 0f, 0f);
                case "fine": return new Style(tint, sat, grey, solid, clear, 0.075f, 1f, 0.06f, 0.5f);
                case "bright": return new Style(tint, sat, grey, solid, clear, 0.26f, 1.7f, 0.13f, 1.4f);
                default: return new Style(tint, sat, grey, solid, clear, SHINE, RIM_DP, EDGE, 1f);
            }
        }
    }

    /**
     * Clear glass: how far it darkens the picture behind it, how much more under a panel's text, and at most how much
     * more where the picture behind is bright (half of how far its mean brightness is above BRIGHT_FROM).
     */
    private static final float CLEAR_TINT = 0.12f, CLEAR_PANEL_DIM = 0.1f, CLEAR_BRIGHT_DIM = 0.25f, BRIGHT_FROM = 0.3f;

    /** The look every glass takes (Config's glass_material and glass_edge, set by Home and Settings). */
    private static Style current = Style.of("standard", "standard");
    /** This glass's own look, for the side-by-side comparisons in Settings; null takes {@link #current}. */
    private Style own;

    static void style(String material, String edge) {
        current = Style.of(material, edge);
    }

    /** A look for this glass only (Settings' comparison tiles). */
    void preview(String material, String edge) {
        own = Style.of(material, edge);
        rimW = rimH = 0;
        invalidateSelf();
    }

    private Style look() {
        return own != null ? own : current;
    }

    /** Settings' comparison tiles: sample the picture this far (px) from where the glass is, so every tile shows the
     *  same piece of it and only the glass differs. */
    private float shiftX, shiftY;

    void shift(float x, float y) {
        if (x == shiftX && y == shiftY) return;
        shiftX = x;
        shiftY = y;
        invalidateSelf();
    }

    private final View host;
    private final float radius;
    private final float density;
    private final boolean panel;
    /** Nothing but Home's wallpaper is behind this glass ({@link #overWallpaperOnly}). */
    private boolean bare;
    /** The glass is over Home's wallpaper, so it can show it; false over anything else (tint only). */
    private boolean overWallpaper;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint rimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Matrix matrix = new Matrix();
    private final RectF rect = new RectF();
    private final int[] loc = new int[2];
    private final int[] drawnAt = new int[2];
    private Object shader;   // RuntimeShader on Android 13 and later; Object so older Androids never load the class
    /** The shader would not compile or run here: every glass draws tinted from then on, rather than Home crashing. */
    private static boolean shaderFailed;
    private BitmapShader backdropShader;
    private Bitmap backdropBitmap;
    /** The picture the glass fades from while Backdrop fades (with the wallpaper), and where it is drawn from. */
    private BitmapShader beforeShader;
    private Bitmap beforeBitmap;
    private final Matrix beforeMatrix = new Matrix();
    private Shader none;
    private int rimW, rimH;
    private int alpha = 255;
    /** Clear glass: the mean brightness (0 to 1) of the picture behind it, and over what and where it was measured. */
    private float luma;
    private Bitmap lumaOf;
    private int lumaX, lumaY, lumaW, lumaH;
    /** The tint drawn now: eased towards the one the picture and the material ask for, so a change never jumps. */
    private float tintNow = -1f;

    private final ViewTreeObserver.OnPreDrawListener moved = () -> {
        if (seesBackdrop()) {
            hostLocation(loc);
            if (loc[0] != drawnAt[0] || loc[1] != drawnAt[1]) invalidateSelf();
        }
        return true;
    };

    private LiquidGlass(View host, float radiusPx, boolean panel, boolean overWallpaper) {
        this.host = host;
        this.radius = radiusPx;
        this.panel = panel;
        this.overWallpaper = overWallpaper;
        density = host.getResources().getDisplayMetrics().density;
        rimPaint.setStyle(Paint.Style.STROKE);
    }

    /**
     * Makes this glass the view's background. {@code radiusPx} {@link #CAPSULE} rounds the short sides fully; a panel
     * is frosted (Backdrop's frost), as it carries more text, and a pill shows the picture only lightly blurred.
     */
    static LiquidGlass install(View host, float radiusPx, boolean panel, boolean overWallpaper) {
        LiquidGlass glass = new LiquidGlass(host, radiusPx, panel, overWallpaper);
        host.setBackground(glass);
        host.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(View v) {
                glass.attach();
            }

            @Override
            public void onViewDetachedFromWindow(View v) {
                glass.detach();
            }
        });
        if (host.isAttachedToWindow()) glass.attach();
        return glass;
    }

    private void attach() {
        Backdrop.listen(this);
        host.getViewTreeObserver().addOnPreDrawListener(moved);
    }

    private void detach() {
        Backdrop.unlisten(this);
        host.getViewTreeObserver().removeOnPreDrawListener(moved);
    }

    /**
     * Nothing but Home's wallpaper is behind this glass (the status pill, the weather card, Settings' comparison
     * chips over their window onto the wallpaper), so clear glass may show it as sharp as the screen does.
     */
    LiquidGlass overWallpaperOnly() {
        bare = true;
        invalidateSelf();
        return this;
    }

    /** Over Home's wallpaper or not: Control Center can come up over Home or over any app. */
    void setOverWallpaper(boolean over) {
        if (over == overWallpaper) return;
        overWallpaper = over;
        invalidateSelf();
    }

    @Override
    public void onBackdropChanged() {
        backdropShader = null;
        backdropBitmap = null;
        invalidateSelf();
    }

    private boolean seesBackdrop() {
        return overWallpaper && Backdrop.get() != null;
    }

    private void hostLocation(int[] out) {
        host.getLocationOnScreen(out);
    }

    private float cornerRadius(int w, int h) {
        float max = Math.min(w, h) / 2f;
        return radius < 0f ? max : Math.min(radius, max);
    }

    @Override
    public void draw(Canvas canvas) {
        Rect b = getBounds();
        int w = b.width(), h = b.height();
        if (w <= 0 || h <= 0) return;
        float r = cornerRadius(w, h);
        if (Build.VERSION.SDK_INT >= 33 && canvas.isHardwareAccelerated() && !shaderFailed) {
            try {
                drawGlass(canvas, b, w, h, r);
                return;
            } catch (IllegalArgumentException | IllegalStateException failure) {
                shaderFailed = true;
                Log.w("TvHome.Glass", "liquid_glass shader unavailable, drawing tinted glass: " + failure);
            }
        }
        drawTinted(canvas, b, w, h, r);
    }

    @android.annotation.TargetApi(33)
    private void drawGlass(Canvas canvas, Rect b, int w, int h, float r) {
        if (shader == null) shader = new RuntimeShader(SHADER);
        RuntimeShader s = (RuntimeShader) shader;
        Style st = look();
        float bevel = Math.max(1f, Math.min(Math.min(w, h) * 0.3f, 36f * density));
        s.setFloatUniform("size", w, h);
        s.setFloatUniform("radius", r);
        s.setFloatUniform("bevel", bevel);
        s.setFloatUniform("bend", bevel * st.bend);
        s.setFloatUniform("sat", st.sat);
        s.setFloatUniform("shine", st.shine);
        s.setFloatUniform("rimWidth", Math.max(0.01f, st.rim * density));
        s.setFloatUniform("edgeWidth", st.edge > 0f ? EDGE_DP * density : 0.01f);
        s.setFloatUniform("edge", st.edge);
        boolean sharp = st.clear && bare;
        // Clear glass does not frost: the picture as the screen shows it where only the wallpaper is behind the glass,
        // the light copy elsewhere. The other materials frost a panel and blur a pill lightly.
        Bitmap picture = !overWallpaper || st.solid ? null
                : sharp ? Backdrop.sharp() : panel && !st.clear ? Backdrop.frost() : Backdrop.get();
        if (picture != null) {
            if (backdropShader == null || backdropBitmap != picture) {
                backdropShader = new BitmapShader(picture, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
                backdropShader.setFilterMode(BitmapShader.FILTER_MODE_LINEAR);
                backdropBitmap = picture;
            }
            DisplayMetrics m = host.getResources().getDisplayMetrics();
            hostLocation(loc);
            drawnAt[0] = loc[0];
            drawnAt[1] = loc[1];
            Backdrop.place(matrix, picture, m.widthPixels, m.heightPixels, loc[0] + b.left + shiftX, loc[1] + b.top + shiftY);
            backdropShader.setLocalMatrix(matrix);
            s.setInputShader("backdrop", backdropShader);
            Bitmap before = sharp ? Backdrop.previousSharp()
                    : panel && !st.clear ? Backdrop.previousFrost() : Backdrop.previous();
            float blend = before == null ? 1f : Backdrop.blend();
            if (before != null && blend < 1f) {
                if (beforeShader == null || beforeBitmap != before) {
                    beforeShader = new BitmapShader(before, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
                    beforeShader.setFilterMode(BitmapShader.FILTER_MODE_LINEAR);
                    beforeBitmap = before;
                }
                Backdrop.place(beforeMatrix, before, m.widthPixels, m.heightPixels,
                        loc[0] + b.left + shiftX, loc[1] + b.top + shiftY);
                beforeShader.setLocalMatrix(beforeMatrix);
                s.setInputShader("before", beforeShader);
                invalidateSelf();   // the next frame takes the fade further
            } else {
                beforeShader = null;
                beforeBitmap = null;
                s.setInputShader("before", backdropShader);
                blend = 1f;
            }
            s.setFloatUniform("blend", blend);
            s.setFloatUniform("useBackdrop", 1f);
            float tint = panel ? st.panelTint : st.tint;
            Bitmap light = st.clear ? Backdrop.get() : null;
            if (light != null) {
                float bright = lumaBehind(light, m, Math.round(loc[0] + b.left + shiftX), Math.round(loc[1] + b.top + shiftY), w, h);
                tint += Math.min(CLEAR_BRIGHT_DIM, Math.max(0f, (bright - BRIGHT_FROM) * 0.5f));
            }
            if (tintNow < 0f || Math.abs(tint - tintNow) < 0.004f) {
                tintNow = tint;
            } else {
                tintNow += (tint - tintNow) * 0.12f;
                invalidateSelf();   // the next frame eases it further
            }
            s.setFloatUniform("tint", st.grey, st.grey, st.grey, tintNow);
            s.setFloatUniform("solid", 0f, 0f, 0f, 0f);
        } else {
            if (none == null) none = new BitmapShader(Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888),
                    Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            s.setInputShader("backdrop", none);
            s.setInputShader("before", none);
            s.setFloatUniform("blend", 1f);
            s.setFloatUniform("useBackdrop", 0f);
            s.setFloatUniform("tint", 0f, 0f, 0f, 0f);
            s.setFloatUniform("solid", SURFACE_RG, SURFACE_RG, SURFACE_B, SURFACE_ALPHA);
        }
        paint.setShader(s);
        paint.setAlpha(alpha);
        canvas.save();
        canvas.translate(b.left, b.top);
        canvas.drawRect(0, 0, w, h, paint);
        canvas.restore();
    }

    /**
     * The mean brightness (0 to 1) of the light copy (screen-shaped) under the glass at ({@code x}, {@code y}),
     * {@code w} by {@code h} px on screen, from a 16 by 8 grid of its pixels; measured again only when the picture or
     * the place changes.
     */
    private float lumaBehind(Bitmap light, DisplayMetrics m, int x, int y, int w, int h) {
        if (light == lumaOf && x == lumaX && y == lumaY && w == lumaW && h == lumaH) return luma;
        float sx = light.getWidth() / (float) m.widthPixels, sy = light.getHeight() / (float) m.heightPixels;
        float sum = 0f;
        int n = 0;
        for (int j = 0; j < 8; j++) {
            for (int i = 0; i < 16; i++) {
                int px = (int) ((x + (i + 0.5f) * w / 16f) * sx), py = (int) ((y + (j + 0.5f) * h / 8f) * sy);
                if (px < 0 || py < 0 || px >= light.getWidth() || py >= light.getHeight()) continue;
                int c = light.getPixel(px, py);
                sum += (0.2126f * ((c >> 16) & 0xFF) + 0.7152f * ((c >> 8) & 0xFF) + 0.0722f * (c & 0xFF)) / 255f;
                n++;
            }
        }
        lumaOf = light;
        lumaX = x;
        lumaY = y;
        lumaW = w;
        lumaH = h;
        luma = n > 0 ? sum / n : 0f;
        return luma;
    }

    /** No shader: the glass's surface grey as a fill, and its rim as a fine stroke, brighter at the top left. */
    private void drawTinted(Canvas canvas, Rect b, int w, int h, float r) {
        paint.setShader(null);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0xFF1C1C1F);
        paint.setAlpha(Math.round(Color.alpha(paint.getColor()) * alpha / 255f));
        rect.set(b);
        canvas.drawRoundRect(rect, r, r, paint);
        if (w != rimW || h != rimH) {
            rimW = w;
            rimH = h;
            rimPaint.setShader(new LinearGradient(b.left, b.top, b.right, b.bottom,
                    new int[]{0x38FFFFFF, 0x1AFFFFFF, 0x14FFFFFF, 0x24FFFFFF}, new float[]{0f, 0.38f, 0.68f, 1f},
                    Shader.TileMode.CLAMP));
        }
        Style st = look();
        if (st.rim <= 0f) return;
        float stroke = Math.max(1f, st.rim * density);
        rimPaint.setStrokeWidth(stroke);
        rimPaint.setAlpha(Math.round(alpha * Math.min(1f, st.shine / SHINE)));
        rect.inset(stroke / 2f, stroke / 2f);
        canvas.drawRoundRect(rect, r - stroke / 2f, r - stroke / 2f, rimPaint);
    }

    @Override
    public void getOutline(Outline outline) {
        Rect b = getBounds();
        outline.setRoundRect(b, cornerRadius(b.width(), b.height()));
        outline.setAlpha(alpha / 255f);
    }

    @Override
    public void setAlpha(int alpha) {
        if (alpha == this.alpha) return;
        this.alpha = alpha;
        invalidateSelf();
    }

    @Override
    public int getAlpha() {
        return alpha;
    }

    @Override
    public void setColorFilter(ColorFilter colorFilter) {
    }

    @Override
    public int getOpacity() {
        return PixelFormat.TRANSLUCENT;
    }
}

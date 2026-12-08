package com.gathin.tvhome;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/**
 * weather: today's weather and air at the TV's place, from Open-Meteo (open-meteo.com, free, no key; weather data
 * CC BY 4.0). The forecast gives the hour's temperature and sky, every hour of today and the day's high and low; the
 * air-quality API gives PM2.5 from the Copernicus atmosphere model (CAMS), a model's estimate rather than a station's
 * measurement, for the TV's place and, in the same request, for {@link #CITIES}, about a hundred and twenty large
 * cities around the world, so the place's rank among them can be told. The place is the TV's own location setting
 * (Xiaomi's mitv_user_location, a city the owner picked) unless weather_place names one. Two requests every 30
 * minutes while Home is on screen; the last answer is kept, so Home shows it at once after a restart.
 */
final class Weather {
    private static final String TAG = "TvHome.Weather";
    static final long REFRESH_MS = 30L * 60 * 1000;
    private static final String PREFS = "weather";

    /** Where the weather is for. */
    static final class Place {
        final double lat, lon;
        final String name;

        Place(double lat, double lon, String name) {
            this.lat = lat;
            this.lon = lon;
            this.name = name;
        }

        String key() {
            return String.format(Locale.ROOT, "%.2f,%.2f", lat, lon);
        }
    }

    /** One answer. Temperatures in °C; hourly is today from 0:00 local time, NaN where missing. */
    static final class Report {
        String place = "";
        String placeKey = "";
        long fetchedAt;
        float now = Float.NaN;
        int code = -1;
        boolean day = true;
        float[] hourly = new float[0];
        float high = Float.NaN, low = Float.NaN;
        /** The hour of day the report was made for (the forecast's current time), 0..23. */
        int hour = -1;
        float pm25 = Float.NaN;
        /** 1 is the most polluted of rankOf cities (the place among them); 0 when unknown. */
        int rank, rankOf;
        /** The city with the most PM2.5 among them and its value, for Settings. */
        String worst = "";
        float worstPm = Float.NaN;

        boolean hasWeather() {
            return !Float.isNaN(now) && code >= 0;
        }

        JSONObject toJson() throws JSONException {
            JSONObject o = new JSONObject();
            o.put("place", place).put("placeKey", placeKey).put("fetchedAt", fetchedAt).put("code", code)
                    .put("day", day).put("hour", hour).put("rank", rank).put("rankOf", rankOf).put("worst", worst);
            if (!Float.isNaN(now)) o.put("now", now);
            if (!Float.isNaN(high)) o.put("high", high);
            if (!Float.isNaN(low)) o.put("low", low);
            if (!Float.isNaN(pm25)) o.put("pm25", pm25);
            if (!Float.isNaN(worstPm)) o.put("worstPm", worstPm);
            JSONArray h = new JSONArray();
            for (float t : hourly) h.put(Float.isNaN(t) ? JSONObject.NULL : (Object) (double) t);
            o.put("hourly", h);
            return o;
        }

        static Report fromJson(JSONObject o) {
            Report r = new Report();
            r.place = o.optString("place", "");
            r.placeKey = o.optString("placeKey", "");
            r.fetchedAt = o.optLong("fetchedAt", 0);
            r.code = o.optInt("code", -1);
            r.day = o.optBoolean("day", true);
            r.hour = o.optInt("hour", -1);
            r.rank = o.optInt("rank", 0);
            r.rankOf = o.optInt("rankOf", 0);
            r.worst = o.optString("worst", "");
            r.now = (float) o.optDouble("now", Double.NaN);
            r.high = (float) o.optDouble("high", Double.NaN);
            r.low = (float) o.optDouble("low", Double.NaN);
            r.pm25 = (float) o.optDouble("pm25", Double.NaN);
            r.worstPm = (float) o.optDouble("worstPm", Double.NaN);
            JSONArray h = o.optJSONArray("hourly");
            if (h != null) {
                r.hourly = new float[h.length()];
                for (int i = 0; i < h.length(); i++) r.hourly[i] = (float) h.optDouble(i, Double.NaN);
            }
            return r;
        }
    }

    /**
     * Large cities for the PM2.5 rank: every inhabited continent, the capitals and the biggest metropolises, with a
     * share of China's largest cities. Coordinates of their centres, to two decimals (the model's grid is coarser).
     */
    static final String[][] CITIES = {
            {"北京", "39.90", "116.41"}, {"上海", "31.23", "121.47"}, {"广州", "23.13", "113.26"},
            {"深圳", "22.54", "114.06"}, {"重庆", "29.56", "106.55"}, {"武汉", "30.59", "114.31"},
            {"西安", "34.34", "108.94"}, {"杭州", "30.27", "120.16"}, {"南京", "32.06", "118.80"},
            {"天津", "39.13", "117.20"}, {"沈阳", "41.80", "123.43"}, {"哈尔滨", "45.80", "126.53"},
            {"郑州", "34.75", "113.63"}, {"长沙", "28.23", "112.94"}, {"昆明", "25.04", "102.71"},
            {"乌鲁木齐", "43.83", "87.62"}, {"拉萨", "29.65", "91.17"}, {"香港", "22.32", "114.17"},
            {"台北", "25.03", "121.57"}, {"兰州", "36.06", "103.83"}, {"成都", "30.66", "104.07"},
            {"东京", "35.68", "139.69"}, {"大阪", "34.69", "135.50"}, {"首尔", "37.57", "126.98"},
            {"釜山", "35.18", "129.08"}, {"乌兰巴托", "47.89", "106.91"}, {"新德里", "28.61", "77.21"},
            {"孟买", "19.08", "72.88"}, {"加尔各答", "22.57", "88.36"}, {"班加罗尔", "12.97", "77.59"},
            {"金奈", "13.08", "80.27"}, {"卡拉奇", "24.86", "67.01"}, {"拉合尔", "31.55", "74.34"},
            {"达卡", "23.81", "90.41"}, {"加德满都", "27.72", "85.32"}, {"科伦坡", "6.93", "79.86"},
            {"曼谷", "13.76", "100.50"}, {"河内", "21.03", "105.85"}, {"胡志明市", "10.82", "106.63"},
            {"雅加达", "-6.21", "106.85"}, {"马尼拉", "14.60", "120.98"}, {"吉隆坡", "3.14", "101.69"},
            {"新加坡", "1.35", "103.82"}, {"仰光", "16.87", "96.20"}, {"金边", "11.56", "104.92"},
            {"塔什干", "41.30", "69.24"}, {"阿拉木图", "43.24", "76.89"}, {"德黑兰", "35.69", "51.39"},
            {"巴格达", "33.31", "44.36"}, {"利雅得", "24.71", "46.68"}, {"迪拜", "25.20", "55.27"},
            {"多哈", "25.29", "51.53"}, {"科威特城", "29.38", "47.99"}, {"伊斯坦布尔", "41.01", "28.98"},
            {"安卡拉", "39.93", "32.86"}, {"特拉维夫", "32.09", "34.78"}, {"喀布尔", "34.56", "69.21"},
            {"伦敦", "51.51", "-0.13"}, {"巴黎", "48.86", "2.35"}, {"柏林", "52.52", "13.40"},
            {"马德里", "40.42", "-3.70"}, {"罗马", "41.90", "12.50"}, {"米兰", "45.46", "9.19"},
            {"阿姆斯特丹", "52.37", "4.90"}, {"布鲁塞尔", "50.85", "4.35"}, {"维也纳", "48.21", "16.37"},
            {"苏黎世", "47.38", "8.54"}, {"斯德哥尔摩", "59.33", "18.07"}, {"奥斯陆", "59.91", "10.75"},
            {"赫尔辛基", "60.17", "24.94"}, {"哥本哈根", "55.68", "12.57"}, {"华沙", "52.23", "21.01"},
            {"布拉格", "50.08", "14.44"}, {"布达佩斯", "47.50", "19.04"}, {"雅典", "37.98", "23.73"},
            {"里斯本", "38.72", "-9.14"}, {"都柏林", "53.35", "-6.26"}, {"莫斯科", "55.76", "37.62"},
            {"圣彼得堡", "59.93", "30.36"}, {"基辅", "50.45", "30.52"}, {"布加勒斯特", "44.43", "26.10"},
            {"贝尔格莱德", "44.79", "20.45"}, {"索非亚", "42.70", "23.32"}, {"开罗", "30.04", "31.24"},
            {"拉各斯", "6.52", "3.38"}, {"金沙萨", "-4.44", "15.27"}, {"约翰内斯堡", "-26.20", "28.05"},
            {"开普敦", "-33.92", "18.42"}, {"内罗毕", "-1.29", "36.82"}, {"亚的斯亚贝巴", "9.03", "38.74"},
            {"卡萨布兰卡", "33.57", "-7.59"}, {"阿尔及尔", "36.75", "3.06"}, {"达喀尔", "14.72", "-17.47"},
            {"阿克拉", "5.60", "-0.19"}, {"喀土穆", "15.50", "32.56"}, {"达累斯萨拉姆", "-6.79", "39.21"},
            {"纽约", "40.71", "-74.01"}, {"洛杉矶", "34.05", "-118.24"}, {"芝加哥", "41.88", "-87.63"},
            {"休斯敦", "29.76", "-95.37"}, {"旧金山", "37.77", "-122.42"}, {"西雅图", "47.61", "-122.33"},
            {"华盛顿", "38.91", "-77.04"}, {"迈阿密", "25.76", "-80.19"}, {"多伦多", "43.65", "-79.38"},
            {"温哥华", "49.28", "-123.12"}, {"蒙特利尔", "45.50", "-73.57"}, {"墨西哥城", "19.43", "-99.13"},
            {"危地马拉城", "14.63", "-90.51"}, {"哈瓦那", "23.11", "-82.37"}, {"波哥大", "4.71", "-74.07"},
            {"利马", "-12.05", "-77.04"}, {"圣地亚哥", "-33.45", "-70.67"}, {"布宜诺斯艾利斯", "-34.60", "-58.38"},
            {"圣保罗", "-23.55", "-46.63"}, {"里约热内卢", "-22.91", "-43.17"}, {"加拉加斯", "10.48", "-66.90"},
            {"基多", "-0.18", "-78.47"}, {"悉尼", "-33.87", "151.21"}, {"墨尔本", "-37.81", "144.96"},
            {"布里斯班", "-27.47", "153.03"}, {"珀斯", "-31.95", "115.86"}, {"奥克兰", "-36.85", "174.76"},
    };

    private static final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "TvHome-weather");
        t.setPriority(Thread.MIN_PRIORITY);
        return t;
    });
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static volatile boolean busy;

    private Weather() {
    }

    /**
     * weather_place ("latitude,longitude,name") when the theme gives one, else the TV's location setting: a city the
     * owner chose in Xiaomi's settings, which Xiaomi's own weather uses. Null when neither is there.
     */
    static Place place(Context ctx, Config cfg) {
        Place p = parsePlace(cfg.weatherPlace);
        if (p != null) return p;
        try {
            String raw = Settings.System.getString(ctx.getContentResolver(), "mitv_user_location");
            if (raw == null) raw = Settings.System.getString(ctx.getContentResolver(), "mitv_location");
            if (raw == null) return null;
            JSONObject o = new JSONObject(raw);
            double lat = Double.parseDouble(o.optString("latitude", "x"));
            double lon = Double.parseDouble(o.optString("longitude", "x"));
            String name = o.optString("city", "").trim();
            if (name.isEmpty()) name = o.optString("district", "").trim();
            if (Math.abs(lat) > 90 || Math.abs(lon) > 180) return null;
            return new Place(lat, lon, name);
        } catch (RuntimeException | JSONException e) {
            Log.w(TAG, "No location from the TV's settings: " + e);
            return null;
        }
    }

    static Place parsePlace(String raw) {
        if (raw == null || raw.trim().isEmpty()) return null;
        String[] parts = raw.split(",", 3);
        if (parts.length < 2) return null;
        try {
            double lat = Double.parseDouble(parts[0].trim()), lon = Double.parseDouble(parts[1].trim());
            if (Math.abs(lat) > 90 || Math.abs(lon) > 180) return null;
            return new Place(lat, lon, parts.length > 2 ? parts[2].trim() : "");
        } catch (NumberFormatException e) {
            return null;
        }
    }

    static Report cached(Context ctx) {
        String raw = prefs(ctx).getString("report", null);
        if (raw == null) return null;
        try {
            return Report.fromJson(new JSONObject(raw));
        } catch (JSONException e) {
            return null;
        }
    }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** Whether the cached report is for this place, recent enough and from today (its hours are one day's). */
    static boolean fresh(Report r, Place p, long now) {
        return r != null && p != null && p.key().equals(r.placeKey) && now - r.fetchedAt < REFRESH_MS
                && now >= r.fetchedAt && msToMidnight(r.fetchedAt) > now - r.fetchedAt;
    }

    /** Milliseconds from t to the next local midnight. */
    static long msToMidnight(long t) {
        java.util.Calendar c = java.util.Calendar.getInstance();
        c.setTimeInMillis(t);
        c.add(java.util.Calendar.DAY_OF_YEAR, 1);
        c.set(java.util.Calendar.HOUR_OF_DAY, 0);
        c.set(java.util.Calendar.MINUTE, 0);
        c.set(java.util.Calendar.SECOND, 0);
        c.set(java.util.Calendar.MILLISECOND, 0);
        return c.getTimeInMillis() - t;
    }

    /** Fetches in the background; done runs on the main thread with the new report, or with null when it failed. */
    static void refresh(Context ctx, Place p, Consumer<Report> done) {
        if (p == null || busy) return;
        busy = true;
        Context app = ctx.getApplicationContext();
        worker.execute(() -> {
            Report r = null;
            try {
                r = fetch(p);
                prefs(app).edit().putString("report", r.toJson().toString()).apply();
            } catch (IOException | JSONException | RuntimeException e) {
                Log.w(TAG, "Weather fetch failed: " + e);
                r = null;
            } finally {
                busy = false;
            }
            Report result = r;
            main.post(() -> done.accept(result));
        });
    }

    private static Report fetch(Place p) throws IOException, JSONException {
        Report r = new Report();
        r.place = p.name;
        r.placeKey = p.key();
        String lat = String.format(Locale.ROOT, "%.2f", p.lat), lon = String.format(Locale.ROOT, "%.2f", p.lon);
        JSONObject f = new JSONObject(get("https://api.open-meteo.com/v1/forecast?latitude=" + lat + "&longitude=" + lon
                + "&current=temperature_2m,weather_code,is_day&hourly=temperature_2m"
                + "&daily=temperature_2m_max,temperature_2m_min&timezone=auto&forecast_days=1"));
        JSONObject current = f.getJSONObject("current");
        r.now = (float) current.getDouble("temperature_2m");
        r.code = current.getInt("weather_code");
        r.day = current.optInt("is_day", 1) == 1;
        String time = current.optString("time", "");
        if (time.length() >= 13) {
            try {
                r.hour = Integer.parseInt(time.substring(11, 13));
            } catch (NumberFormatException ignored) {
            }
        }
        JSONArray temps = f.getJSONObject("hourly").getJSONArray("temperature_2m");
        r.hourly = new float[temps.length()];
        for (int i = 0; i < temps.length(); i++) r.hourly[i] = (float) temps.optDouble(i, Double.NaN);
        JSONObject daily = f.optJSONObject("daily");
        if (daily != null) {
            r.high = (float) daily.getJSONArray("temperature_2m_max").optDouble(0, Double.NaN);
            r.low = (float) daily.getJSONArray("temperature_2m_min").optDouble(0, Double.NaN);
        }
        try {
            air(p, r);
        } catch (IOException | JSONException | RuntimeException e) {
            // The weather still shows without the air line.
            Log.w(TAG, "Air quality fetch failed: " + e);
        }
        r.fetchedAt = System.currentTimeMillis();
        return r;
    }

    /** PM2.5 now at the place and at every city in one request; the place's rank among them, worst first. */
    private static void air(Place p, Report r) throws IOException, JSONException {
        StringBuilder lats = new StringBuilder(String.format(Locale.ROOT, "%.2f", p.lat));
        StringBuilder lons = new StringBuilder(String.format(Locale.ROOT, "%.2f", p.lon));
        int self = -1;
        for (int i = 0; i < CITIES.length; i++) {
            double clat = Double.parseDouble(CITIES[i][1]), clon = Double.parseDouble(CITIES[i][2]);
            // The place's own city is in the list: count it once, as the place.
            if (self < 0 && Math.abs(clat - p.lat) < 0.3 && Math.abs(clon - p.lon) < 0.3) {
                self = i;
                continue;
            }
            lats.append(',').append(CITIES[i][1]);
            lons.append(',').append(CITIES[i][2]);
        }
        JSONArray all = new JSONArray(get("https://air-quality-api.open-meteo.com/v1/air-quality?latitude=" + lats
                + "&longitude=" + lons + "&current=pm2_5&timezone=auto"));
        r.pm25 = pm(all.getJSONObject(0));
        if (Float.isNaN(r.pm25)) return;
        int worse = 0, counted = 1, at = 1;
        for (int i = 0; i < CITIES.length; i++) {
            if (i == self) continue;
            float v = at < all.length() ? pm(all.getJSONObject(at)) : Float.NaN;
            at++;
            if (Float.isNaN(v)) continue;
            counted++;
            if (v > r.pm25) worse++;
            if (Float.isNaN(r.worstPm) || v > r.worstPm) {
                r.worstPm = v;
                r.worst = CITIES[i][0];
            }
        }
        r.rank = worse + 1;
        r.rankOf = counted;
    }

    private static float pm(JSONObject o) {
        JSONObject c = o.optJSONObject("current");
        return c == null || c.isNull("pm2_5") ? Float.NaN : (float) c.optDouble("pm2_5", Double.NaN);
    }

    private static String get(String url) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(10_000);
        c.setReadTimeout(15_000);
        c.setRequestProperty("User-Agent", "TvHome");
        c.setRequestProperty("Accept", "application/json");
        try {
            int code = c.getResponseCode();
            if (code != 200) throw new IOException("HTTP " + code);
            try (InputStream in = c.getInputStream()) {
                ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                byte[] buffer = new byte[8192];
                int n;
                while ((n = in.read(buffer)) != -1) {
                    if (bytes.size() + n > 512 * 1024) throw new IOException("Answer too large");
                    bytes.write(buffer, 0, n);
                }
                return bytes.toString("UTF-8");
            }
        } finally {
            c.disconnect();
        }
    }

    // ---- words ----

    /** China's PM2.5 grades (HJ 633-2012, 24-hour breakpoints): 0 excellent .. 5 severe. */
    static int pmGrade(float pm) {
        if (pm <= 35) return 0;
        if (pm <= 75) return 1;
        if (pm <= 115) return 2;
        if (pm <= 150) return 3;
        if (pm <= 250) return 4;
        return 5;
    }

    static int pmColor(int grade) {
        switch (grade) {
            case 0: return 0xFF4CD97B;
            case 1: return 0xFFF5D547;
            case 2: return 0xFFFF9F43;
            case 3: return 0xFFFF5B5B;
            case 4: return 0xFFB45CFF;
            default: return 0xFFB0303F;
        }
    }

    static int pmWord(int grade) {
        switch (grade) {
            case 0: return R.string.weather_pm_0;
            case 1: return R.string.weather_pm_1;
            case 2: return R.string.weather_pm_2;
            case 3: return R.string.weather_pm_3;
            case 4: return R.string.weather_pm_4;
            default: return R.string.weather_pm_5;
        }
    }

    /** The sky in a word, from the WMO weather code. */
    static int skyWord(int code) {
        switch (code) {
            case 0: return R.string.weather_clear;
            case 1: return R.string.weather_mostly_clear;
            case 2: return R.string.weather_partly_cloudy;
            case 3: return R.string.weather_overcast;
            case 45: case 48: return R.string.weather_fog;
            case 51: case 53: case 55: case 56: case 57: return R.string.weather_drizzle;
            case 61: return R.string.weather_light_rain;
            case 63: return R.string.weather_rain;
            case 65: return R.string.weather_heavy_rain;
            case 66: case 67: return R.string.weather_freezing_rain;
            case 71: case 77: return R.string.weather_light_snow;
            case 73: return R.string.weather_snow;
            case 75: return R.string.weather_heavy_snow;
            case 80: case 81: return R.string.weather_showers;
            case 82: return R.string.weather_heavy_showers;
            case 85: case 86: return R.string.weather_snow_showers;
            case 95: return R.string.weather_thunder;
            case 96: case 99: return R.string.weather_thunder_hail;
            default: return R.string.weather_unknown;
        }
    }
}

package com.cointicker.overlay;

import android.app.AppOpsManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Process;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.Currency;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;

/*
 * Settings, the saved price record and number formatting.
 * This is the Android copy of extension/shared.js: same keys, same defaults, same rules,
 * except that "sites" are "apps" here (Android doesn't tell other apps which website is open).
 *
 * Settings and prices are each stored as one JSON string in SharedPreferences, so one change
 * listener (in OverlayService and MainActivity) sees every change.
 */
final class Store {
    private Store() {}

    static final String PREFS = "coin_ticker";
    static final String KEY_SETTINGS = "settings";
    static final String KEY_RECORD = "record";

    static final String[] COINS = {"bitcoin", "monero"};
    static final String[] COIN_SYMBOLS = {"BTC", "XMR"};
    static final String[] COIN_LABELS = {"Bitcoin", "Monero"};

    static final String[] CURRENCIES = {"usd", "eur", "gbp"};
    static final String[] CURRENCY_LABELS = {"US Dollar", "Euro", "British Pound"};

    static final String[] SOURCES = {"coingecko", "blockchair", "mempool"};
    static final String[] SOURCE_LABELS = {"CoinGecko", "Blockchair", "mempool.space"};
    static final String[] SOURCE_NOTES = {
        "USD, EUR and GBP prices direct from CoinGecko.",
        "USD prices from Blockchair; EUR/GBP converted at European Central Bank daily rates. Updates at most once a minute (free-tier limit).",
        "Bitcoin only, in USD, EUR and GBP. 24-hour change is worked out from mempool.space's hourly price history. Monero prices come from CoinGecko."
    };

    /* Seconds between updates. */
    static final int[] INTERVALS = {30, 60, 120, 300, 600, 1800};

    /*
     * Fonts. The keys match the extension; Android has no rounded system font, so the
     * extension's "rounded" falls back to "system" when settings are cleaned.
     */
    static final String[] FONTS = {"system", "serif", "mono", "condensed", "bold"};
    static final String[] FONT_LABELS = {"System", "Serif", "Monospace", "Condensed", "Heavy"};
    static final String[] FONT_FAMILIES = {"sans-serif", "serif", "monospace", "sans-serif-condensed", "sans-serif-black"};

    static final int[] WEIGHTS = {400, 600, 800};
    static final String[] WEIGHT_LABELS = {"Regular", "Semibold", "Bold"};

    static final String[] STYLE_KEYS = {"fontSize", "fontFamily", "fontWeight", "textColor", "bgColor", "opacity"};
    static final String[] BOOL_KEYS = {"enabled", "showSymbol", "showChange", "compact", "badge", "styleByCoin", "showBoth"};

    /* Settings that belong to particular apps. Export can leave them out. */
    static final String[] APP_KEYS = {"hiddenApps", "appStyles", "appPositions"};
    static final int MAX_ALERTS = 50;

    static int indexOf(String[] list, String v) {
        for (int i = 0; i < list.length; i++) if (list[i].equals(v)) return i;
        return -1;
    }

    static int indexOf(int[] list, int v) {
        for (int i = 0; i < list.length; i++) if (list[i] == v) return i;
        return -1;
    }

    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /* ---------- settings ---------- */

    static JSONObject defaults() {
        try {
            return new JSONObject()
                .put("enabled", true)          /* show the floating price box */
                .put("coin", "bitcoin")
                .put("currency", "usd")
                .put("source", "coingecko")    /* main price source; the others are backups */
                .put("interval", 60)           /* seconds between updates */
                .put("fontSize", 16)           /* sp */
                .put("fontFamily", "system")
                .put("fontWeight", 600)
                .put("textColor", "#ffffff")
                .put("bgColor", "#16181d")
                .put("opacity", 0.9)
                .put("showSymbol", true)       /* small BTC / XMR label before the price */
                .put("showChange", true)       /* 24h change arrow and percent */
                .put("compact", false)         /* $59.6K instead of $59,621 */
                .put("badge", false)           /* price in the notification (the extension's toolbar badge) */
                .put("hiddenApps", new JSONArray())       /* package names where the box is hidden */
                .put("styleByCoin", false)                /* Bitcoin and Monero each have their own look */
                .put("coinStyles", new JSONObject())      /* coin -> partial style */
                .put("appStyles", new JSONObject())       /* package -> partial style, wins over everything */
                .put("pos", new JSONObject().put("x", 0.98).put("y", 0.03)) /* 0..1 across the free screen space */
                .put("appPositions", new JSONObject())    /* package -> {x, y} for apps with their own spot */
                .put("showBoth", false)                   /* Bitcoin and Monero on two lines */
                .put("alerts", new JSONArray());          /* price alerts, see cleanAlerts() */
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    static JSONObject settings(Context c) {
        JSONObject s = defaults();
        try {
            JSONObject saved = new JSONObject(prefs(c).getString(KEY_SETTINGS, "{}"));
            for (Iterator<String> it = saved.keys(); it.hasNext(); ) {
                String k = it.next();
                if (s.has(k)) s.put(k, saved.get(k));
            }
        } catch (JSONException e) {
            /* unreadable settings: start again from the defaults */
        }
        clean(s);
        return s;
    }

    static void save(Context c, JSONObject s) {
        prefs(c).edit().putString(KEY_SETTINGS, s.toString()).apply();
        ToggleTile.update(c);   /* the Quick Settings tile shows whether the box is on */
    }

    static void reset(Context c) {
        prefs(c).edit().remove(KEY_SETTINGS).apply();
    }

    /* Replaces anything invalid with the default, like withDefaults() in shared.js. */
    private static void clean(JSONObject s) {
        try {
            JSONObject d = defaults();
            if (indexOf(COINS, s.optString("coin")) < 0) s.put("coin", d.get("coin"));
            if (indexOf(CURRENCIES, s.optString("currency")) < 0) s.put("currency", d.get("currency"));
            if (indexOf(SOURCES, s.optString("source")) < 0) s.put("source", d.get("source"));
            s.put("interval", Math.max(30, s.optInt("interval", 60)));
            JSONObject main = cleanStyle(s);
            for (String k : STYLE_KEYS) s.put(k, main.has(k) ? main.get(k) : d.get(k));
            for (String k : BOOL_KEYS) s.put(k, s.optBoolean(k, d.getBoolean(k)));
            if (!(s.opt("hiddenApps") instanceof JSONArray)) s.put("hiddenApps", new JSONArray());
            s.put("coinStyles", cleanStyleMap(s.opt("coinStyles")));
            s.put("appStyles", cleanStyleMap(s.opt("appStyles")));
            s.put("pos", cleanPos(s.opt("pos")));
            JSONObject positions = new JSONObject();
            Object raw = s.opt("appPositions");
            if (raw instanceof JSONObject) {
                JSONObject m = (JSONObject) raw;
                for (Iterator<String> it = m.keys(); it.hasNext(); ) {
                    String k = it.next();
                    positions.put(k, cleanPos(m.opt(k)));
                }
            }
            s.put("appPositions", positions);
            s.put("alerts", cleanAlerts(s.opt("alerts")));
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    /* ---------- price alerts (same format as the extension) ---------- */

    /*
     * An alert: {id, coin, currency, price, direction: "above"|"below", active,
     *            triggeredAt, triggeredPrice, seen}
     * Active alerts are checked after every price update. When one goes off it becomes
     * inactive (so it fires once) and stays unseen until the settings screen is opened.
     */
    static JSONArray cleanAlerts(Object v) throws JSONException {
        JSONArray out = new JSONArray();
        if (!(v instanceof JSONArray)) return out;
        JSONArray in = (JSONArray) v;
        for (int i = 0; i < in.length() && out.length() < MAX_ALERTS; i++) {
            JSONObject a = in.optJSONObject(i);
            if (a == null) continue;
            double price = a.optDouble("price");
            if (indexOf(COINS, a.optString("coin")) < 0 || indexOf(CURRENCIES, a.optString("currency")) < 0
                || !(price > 0) || Double.isInfinite(price)) continue;
            String id = a.optString("id");
            if (id.isEmpty()) id = "a" + Long.toString(System.currentTimeMillis(), 36) + i;
            if (id.length() > 40) id = id.substring(0, 40);
            out.put(new JSONObject()
                .put("id", id)
                .put("coin", a.optString("coin"))
                .put("currency", a.optString("currency"))
                .put("price", price)
                .put("direction", "below".equals(a.optString("direction")) ? "below" : "above")
                .put("active", a.optBoolean("active", true))
                .put("triggeredAt", a.optLong("triggeredAt", 0))
                .put("triggeredPrice", a.optDouble("triggeredPrice", 0))
                .put("seen", a.optBoolean("seen", true)));
        }
        return out;
    }

    /* "BTC above $60,000" */
    static String formatAlert(JSONObject a) {
        return COIN_SYMBOLS[Math.max(0, indexOf(COINS, a.optString("coin")))] + " " + a.optString("direction") + " "
            + formatPrice(a.optDouble("price"), a.optString("currency"), false);
    }

    static boolean hasActiveAlerts(JSONObject s) {
        JSONArray a = s.optJSONArray("alerts");
        for (int i = 0; a != null && i < a.length(); i++) {
            if (a.optJSONObject(i).optBoolean("active")) return true;
        }
        return false;
    }

    /* Alerts that went off and haven't been looked at yet (the bell on the box). */
    static List<JSONObject> unseenAlerts(JSONObject s) {
        List<JSONObject> out = new ArrayList<>();
        JSONArray a = s.optJSONArray("alerts");
        for (int i = 0; a != null && i < a.length(); i++) {
            JSONObject x = a.optJSONObject(i);
            if (!x.optBoolean("active") && x.optLong("triggeredAt") > 0 && !x.optBoolean("seen")) out.add(x);
        }
        return out;
    }

    /* The service runs while the box or the notification price is on, or an alert is waiting. */
    static boolean shouldRun(JSONObject s) {
        return s.optBoolean("enabled") || s.optBoolean("badge") || hasActiveAlerts(s);
    }

    /* Coins the box shows: the chosen coin first, then the other one if "show both" is on. */
    static List<String> shownCoins(JSONObject s) {
        List<String> list = new ArrayList<>();
        list.add(s.optString("coin"));
        if (s.optBoolean("showBoth")) for (String c : COINS) if (!list.contains(c)) list.add(c);
        return list;
    }

    /* Coins we must have a price for: the ones on screen plus any with an active alert. */
    static List<String> neededCoins(JSONObject s) {
        List<String> list = shownCoins(s);
        JSONArray a = s.optJSONArray("alerts");
        for (int i = 0; a != null && i < a.length(); i++) {
            JSONObject x = a.optJSONObject(i);
            if (x.optBoolean("active") && !list.contains(x.optString("coin"))) list.add(x.optString("coin"));
        }
        return list;
    }

    /* Is a fresh price missing for anything on screen or any active alert? */
    static boolean missingPrices(JSONObject record, JSONObject s) {
        for (String c : shownCoins(s)) {
            Quote q = quote(record, s, c, s.optString("currency"));
            if (q == null || isStale(q, s)) return true;
        }
        JSONArray a = s.optJSONArray("alerts");
        for (int i = 0; a != null && i < a.length(); i++) {
            JSONObject x = a.optJSONObject(i);
            if (!x.optBoolean("active")) continue;
            Quote q = quote(record, s, x.optString("coin"), x.optString("currency"));
            if (q == null || isStale(q, s)) return true;
        }
        return false;
    }

    /* ---------- export and import (same file format as the extension's options page) ---------- */

    static String exportJson(JSONObject s, boolean includeApps, boolean includeAlerts, String version) throws JSONException {
        JSONObject out = new JSONObject(s.toString());
        if (!includeApps) for (String k : APP_KEYS) out.remove(k);
        if (!includeAlerts) out.remove("alerts");
        java.text.SimpleDateFormat iso = new java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US);
        iso.setTimeZone(java.util.TimeZone.getTimeZone("UTC"));
        return new JSONObject()
            .put("app", "coin-ticker")
            .put("version", version)
            .put("exportedAt", iso.format(new java.util.Date()))
            .put("settings", out)
            .toString(2);
    }

    /*
     * Applies an exported file to the current settings and returns {imported, skipped}.
     * Only known setting names are taken. A value that cleaning would reset (a bad colour,
     * the extension's "rounded" font, a broken position) is skipped, keeping the user's own.
     * Settings that only exist in the browser extension (per-website ones) are ignored.
     * Throws IllegalArgumentException with a readable message for files that aren't ours.
     */
    static int[] importInto(JSONObject current, String text, boolean keepPosition) throws JSONException {
        if (text == null || text.trim().isEmpty()) throw new IllegalArgumentException("There's nothing to import.");
        if (text.length() > 200000) throw new IllegalArgumentException("That's too long to be Coin Ticker settings.");
        JSONObject data;
        try {
            data = new JSONObject(text.trim());
        } catch (JSONException e) {
            throw new IllegalArgumentException("That isn't valid settings text. Make sure all of it was copied, from { to }.");
        }
        JSONObject in = data.optJSONObject("settings");
        if (!"coin-ticker".equals(data.optString("app")) || in == null) {
            throw new IllegalArgumentException("That isn't a Coin Ticker settings file.");
        }
        JSONObject d = defaults();
        int imported = 0, skipped = 0;
        for (Iterator<String> it = d.keys(); it.hasNext(); ) {
            String k = it.next();
            if (!in.has(k)) continue;
            if (keepPosition && ("pos".equals(k) || "appPositions".equals(k))) continue;
            /* Clean the value on its own, on top of the defaults. */
            JSONObject probe = defaults().put(k, in.get(k));
            clean(probe);
            Object cleaned = probe.get(k);
            boolean resetToDefault = String.valueOf(cleaned).equals(String.valueOf(d.get(k)));
            boolean askedForDefault = String.valueOf(in.get(k)).equals(String.valueOf(d.get(k)));
            if (resetToDefault && !askedForDefault) {
                skipped++;
                continue;
            }
            current.put(k, cleaned);
            imported++;
        }
        if (imported == 0) throw new IllegalArgumentException("No usable settings found in that file.");
        clean(current);
        return new int[]{imported, skipped};
    }

    static JSONObject cleanPos(Object v) throws JSONException {
        JSONObject o = v instanceof JSONObject ? (JSONObject) v : new JSONObject();
        return new JSONObject()
            .put("x", clamp01(o.optDouble("x"), 0.98))
            .put("y", clamp01(o.optDouble("y"), 0.03));
    }

    private static double clamp01(double v, double fallback) {
        return Double.isNaN(v) ? fallback : Math.min(1, Math.max(0, v));
    }

    static boolean isHex(String v) {
        return v != null && v.matches("#[0-9a-fA-F]{6}");
    }

    /* "#f93", "F7931A" or "#f7931a" -> "#f7931a"; anything else -> null. */
    static String normalizeHex(String v) {
        if (v == null) return null;
        String h = v.trim();
        if (h.startsWith("#")) h = h.substring(1);
        if (!h.matches("[0-9a-fA-F]{3}|[0-9a-fA-F]{6}")) return null;
        h = h.toLowerCase(Locale.ROOT);
        if (h.length() == 3) {
            h = "" + h.charAt(0) + h.charAt(0) + h.charAt(1) + h.charAt(1) + h.charAt(2) + h.charAt(2);
        }
        return "#" + h;
    }

    /* Keeps only valid style values (used for the main style and each coin/app layer). */
    static JSONObject cleanStyle(Object v) {
        JSONObject out = new JSONObject();
        if (!(v instanceof JSONObject)) return out;
        JSONObject o = (JSONObject) v;
        try {
            double size = o.optDouble("fontSize");
            if (size >= 8 && size <= 96) out.put("fontSize", (int) Math.round(size));
            String font = o.optString("fontFamily");
            if (indexOf(FONTS, font) >= 0) out.put("fontFamily", font);
            int weight = o.optInt("fontWeight", 0);
            if (weight >= 100 && weight <= 900) out.put("fontWeight", weight);
            if (isHex(o.optString("textColor"))) out.put("textColor", o.optString("textColor").toLowerCase(Locale.ROOT));
            if (isHex(o.optString("bgColor"))) out.put("bgColor", o.optString("bgColor").toLowerCase(Locale.ROOT));
            double a = o.optDouble("opacity");
            if (a >= 0 && a <= 1) out.put("opacity", a);
        } catch (JSONException e) {
            /* keep what was valid */
        }
        return out;
    }

    private static JSONObject cleanStyleMap(Object v) throws JSONException {
        JSONObject out = new JSONObject();
        if (!(v instanceof JSONObject)) return out;
        JSONObject m = (JSONObject) v;
        for (Iterator<String> it = m.keys(); it.hasNext(); ) {
            String k = it.next();
            JSONObject st = cleanStyle(m.opt(k));
            if (st.length() > 0) out.put(k, st);
        }
        return out;
    }

    /*
     * Look of the box, in layers (later wins): the main style, then this coin's style
     * (if "separate style for each coin" is on), then this app's style.
     */
    static JSONObject effectiveStyle(JSONObject s, String coin, String app) {
        JSONObject out = new JSONObject();
        try {
            for (String k : STYLE_KEYS) out.put(k, s.get(k));
            if (s.optBoolean("styleByCoin")) merge(out, s.getJSONObject("coinStyles").optJSONObject(coin));
            if (app != null) merge(out, s.getJSONObject("appStyles").optJSONObject(app));
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
        return out;
    }

    static void merge(JSONObject into, JSONObject from) throws JSONException {
        if (from == null) return;
        for (Iterator<String> it = from.keys(); it.hasNext(); ) {
            String k = it.next();
            into.put(k, from.get(k));
        }
    }

    static boolean contains(JSONArray a, String v) {
        for (int i = 0; i < a.length(); i++) if (v.equals(a.optString(i))) return true;
        return false;
    }

    static JSONArray without(JSONArray a, String v) {
        JSONArray out = new JSONArray();
        for (int i = 0; i < a.length(); i++) if (!v.equals(a.optString(i))) out.put(a.optString(i));
        return out;
    }

    /* ---------- prices ---------- */

    static JSONObject record(Context c) {
        try {
            return new JSONObject(prefs(c).getString(KEY_RECORD, "{}"));
        } catch (JSONException e) {
            return new JSONObject();
        }
    }

    static void saveRecord(Context c, JSONObject r) {
        prefs(c).edit().putString(KEY_RECORD, r.toString()).apply();
    }

    /* The numbers for the chosen coin and currency. change is NaN when unknown. */
    static final class Quote {
        double price;
        double change;
        long updated;
        String source;
    }

    static Quote quote(JSONObject record, JSONObject s) {
        return quote(record, s, s.optString("coin"), s.optString("currency"));
    }

    static Quote quote(JSONObject record, JSONObject s, String coin, String cur) {
        JSONObject coins = record.optJSONObject("coins");
        JSONObject c = coins == null ? null : coins.optJSONObject(coin);
        if (c == null) return null;
        Quote q = new Quote();
        q.price = c.optDouble(cur);
        if (Double.isNaN(q.price)) return null;
        q.change = c.optDouble(cur + "_24h_change");
        q.updated = c.optLong("updated");
        q.source = c.optString("source");
        return q;
    }

    /* Blockchair's free tier allows about one request a minute, so it never refreshes faster. */
    static int effectiveInterval(JSONObject s) {
        int i = s.optInt("interval", 60);
        return "blockchair".equals(s.optString("source")) ? Math.max(i, 60) : i;
    }

    /* A price is "stale" when it is older than three refresh periods (and at least 3 minutes). */
    static boolean isStale(Quote q, JSONObject s) {
        if (q == null || q.updated == 0) return true;
        long limit = Math.max(effectiveInterval(s) * 3L, 180L) * 1000L;
        return System.currentTimeMillis() - q.updated > limit;
    }

    /* $59,621 / €54,269 / £45,418. Prices under 1,000 (Monero) keep cents. Compact: $59.6K. */
    static String formatPrice(double value, String currency, boolean compact) {
        if (Double.isNaN(value) || Double.isInfinite(value)) return "—";
        Currency cur = Currency.getInstance(currency.toUpperCase(Locale.ROOT));
        if (compact && value >= 1000) {
            double n;
            String suffix;
            if (value >= 1e9) { n = value / 1e9; suffix = "B"; }
            else if (value >= 1e6) { n = value / 1e6; suffix = "M"; }
            else { n = value / 1e3; suffix = "K"; }
            String num = String.format(Locale.US, "%.1f", n);
            if (num.endsWith(".0")) num = num.substring(0, num.length() - 2);
            return cur.getSymbol(Locale.US) + num + suffix;
        }
        NumberFormat f = NumberFormat.getCurrencyInstance(Locale.US);
        f.setCurrency(cur);
        int digits = value < 1000 ? 2 : 0;
        f.setMinimumFractionDigits(digits);
        f.setMaximumFractionDigits(digits);
        return f.format(value);
    }

    static String formatChange(double pct) {
        if (Double.isNaN(pct) || Double.isInfinite(pct)) return "";
        return (pct >= 0 ? "▲ " : "▼ ") + String.format(Locale.US, "%.1f%%", Math.abs(pct));
    }

    static String timeAgo(long ms) {
        if (ms == 0) return "never";
        long s = Math.round((System.currentTimeMillis() - ms) / 1000.0);
        if (s < 60) return s + "s ago";
        if (s < 3600) return Math.round(s / 60.0) + " min ago";
        return Math.round(s / 3600.0) + " h ago";
    }

    /* ---------- permissions ---------- */

    /* "Usage access", needed only to know which app is in front (per-app settings). */
    @SuppressWarnings("deprecation")
    static boolean usageAccess(Context c) {
        AppOpsManager ops = c.getSystemService(AppOpsManager.class);
        int mode = Build.VERSION.SDK_INT >= 29
            ? ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), c.getPackageName())
            : ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), c.getPackageName());
        return mode == AppOpsManager.MODE_ALLOWED;
    }

    /* Are there any per-app settings at all? Only then is it worth watching which app is in front. */
    static boolean hasAppSettings(JSONObject s) {
        return s.optJSONArray("hiddenApps").length() > 0
            || s.optJSONObject("appStyles").length() > 0
            || s.optJSONObject("appPositions").length() > 0;
    }
}

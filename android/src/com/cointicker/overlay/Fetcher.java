package com.cointicker.overlay;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/*
 * The only part that talks to the internet. Same sources and rules as extension/background.js.
 *
 * Requests go only to:
 *   https://api.coingecko.com   (Bitcoin + Monero, USD/EUR/GBP, 24h change)
 *   https://api.blockchair.com  (Bitcoin + Monero, USD only, 24h change)
 *   https://api.frankfurter.dev (USD->EUR/GBP daily rates, only for Blockchair prices)
 *   https://mempool.space       (Bitcoin only, USD/EUR/GBP; 24h change from its price history)
 * The chosen source is tried first; the others are backups. Nothing about you is sent.
 *
 * refresh() blocks, so OverlayService calls it on its single background thread.
 */
final class Fetcher {
    private Fetcher() {}

    static final String COINGECKO_URL = "https://api.coingecko.com/api/v3/simple/price"
        + "?ids=bitcoin,monero&vs_currencies=usd,eur,gbp&include_24hr_change=true";
    static final String BLOCKCHAIR_URL = "https://api.blockchair.com/stats"; /* one request covers every coin */
    static final String FX_URL = "https://api.frankfurter.dev/v1/latest?base=USD&symbols=EUR,GBP";
    static final String MEMPOOL_URL = "https://mempool.space/api/v1/prices";
    static final String MEMPOOL_HISTORY_URL = "https://mempool.space/api/v1/historical-price?currency=USD&timestamp=";

    static final int TIMEOUT_MS = 10000;
    static final long MIN_GAP_MS = 25000;                    /* never hit the APIs more than about twice a minute */
    static final long FX_MAX_AGE_MS = 6 * 3600 * 1000L;      /* ECB rates change once a day */
    static final long HISTORY_MAX_AGE_MS = 30 * 60 * 1000L;  /* mempool history is hourly */

    private static final String[] PRICE_KEYS = {"usd", "eur", "gbp", "usd_24h_change", "eur_24h_change", "gbp_24h_change"};

    /*
     * Fetch new prices unless the saved ones are still fresh.
     * mode: "auto" (timer, screen on), "force" (Refresh button), "now" (source, coin or currency changed).
     */
    static void refresh(Context c, String mode) {
        try {
            JSONObject s = Store.settings(c);
            JSONObject rec = Store.record(c);
            long now = System.currentTimeMillis();
            long floor = "blockchair".equals(s.optString("source")) ? 55000 : MIN_GAP_MS;
            long gap = "now".equals(mode) ? 0
                : "force".equals(mode) ? floor
                : Math.max(floor, Store.effectiveInterval(s) * 1000L - 5000);
            if (now - rec.optLong("lastAttempt") < gap) return;
            rec.put("lastAttempt", now);

            /*
             * Go down the list until we have every coin needed (on screen or with an active alert).
             * Earlier sources win: a backup only fills in coins the earlier ones didn't give.
             */
            List<String> needed = Store.neededCoins(s);
            JSONObject fresh = null;
            List<String> errors = new ArrayList<>();
            for (String src : order(s.optString("source"))) {
                if (fresh != null && hasAll(fresh, needed)) break;
                try {
                    JSONObject got = run(src, rec, s);
                    if (fresh == null) fresh = new JSONObject();
                    for (Iterator<String> it = got.keys(); it.hasNext(); ) {
                        String id = it.next();
                        if (!fresh.has(id)) fresh.put(id, got.get(id));
                    }
                } catch (Exception e) {
                    errors.add(Store.SOURCE_LABELS[Store.indexOf(Store.SOURCES, src)] + ": " + message(e));
                }
            }

            /* Keep old values for any coin no source could provide this time. */
            JSONObject coins = rec.optJSONObject("coins");
            if (coins == null) coins = new JSONObject();
            if (fresh != null) Store.merge(coins, fresh);
            rec.put("coins", coins);
            if (fresh != null && errors.isEmpty()) rec.remove("error");
            else rec.put("error", fresh != null ? errors.get(0) : join(errors));
            Store.saveRecord(c, rec);
            if (fresh != null) Alerts.check(c, rec);
        } catch (JSONException e) {
            /* can't happen with the values used here; skip this round */
        }
    }

    private static boolean hasAll(JSONObject fresh, List<String> coins) {
        for (String c : coins) if (!fresh.has(c)) return false;
        return true;
    }

    private static String[] order(String source) {
        if ("blockchair".equals(source)) return new String[]{"blockchair", "coingecko", "mempool"};
        if ("mempool".equals(source)) return new String[]{"mempool", "coingecko", "blockchair"};
        return new String[]{"coingecko", "blockchair", "mempool"};
    }

    private static JSONObject run(String src, JSONObject rec, JSONObject s) throws Exception {
        if ("blockchair".equals(src)) return blockchair(rec, s);
        if ("mempool".equals(src)) return mempool(rec);
        return coingecko();
    }

    private static JSONObject coingecko() throws Exception {
        JSONObject d = get(COINGECKO_URL);
        long now = System.currentTimeMillis();
        JSONObject coins = new JSONObject();
        for (String id : Store.COINS) {
            JSONObject x = d.optJSONObject(id);
            if (x == null || Double.isNaN(x.optDouble("usd"))) continue;
            JSONObject o = new JSONObject();
            for (String k : PRICE_KEYS) putNum(o, k, x.optDouble(k));
            coins.put(id, o.put("updated", now).put("source", "CoinGecko"));
        }
        if (!coins.has("bitcoin")) throw new Exception("returned no data");
        return coins;
    }

    /* USD->EUR/GBP rates, cached in the price record for a few hours. */
    private static JSONObject fxRates(JSONObject rec) {
        long now = System.currentTimeMillis();
        JSONObject fx = rec.optJSONObject("fx");
        if (fx != null && now - fx.optLong("updated") < FX_MAX_AGE_MS) return fx;
        try {
            JSONObject r = get(FX_URL).optJSONObject("rates");
            if (r != null && !Double.isNaN(r.optDouble("EUR")) && !Double.isNaN(r.optDouble("GBP"))) {
                rec.put("fx", new JSONObject().put("eur", r.optDouble("EUR")).put("gbp", r.optDouble("GBP")).put("updated", now));
            }
        } catch (Exception e) {
            /* keep any older rates */
        }
        return rec.optJSONObject("fx");
    }

    private static JSONObject blockchair(JSONObject rec, JSONObject s) throws Exception {
        JSONObject d = get(BLOCKCHAIR_URL);
        JSONObject fx = fxRates(rec);
        if (fx == null && !"usd".equals(s.optString("currency"))) throw new Exception("no EUR/GBP exchange rate");
        long now = System.currentTimeMillis();
        JSONObject data = d.optJSONObject("data");
        JSONObject coins = new JSONObject();
        for (String id : Store.COINS) {
            JSONObject chain = data == null ? null : data.optJSONObject(id);
            JSONObject st = chain == null ? null : chain.optJSONObject("data");
            if (st == null || Double.isNaN(st.optDouble("market_price_usd"))) continue;
            double usd = st.optDouble("market_price_usd");
            double chg = st.optDouble("market_price_usd_change_24h_percentage");
            JSONObject o = new JSONObject();
            putNum(o, "usd", usd);
            putNum(o, "usd_24h_change", chg);
            if (fx != null) {
                /* 24h change is measured in USD; converted prices reuse it */
                putNum(o, "eur", usd * fx.optDouble("eur"));
                putNum(o, "gbp", usd * fx.optDouble("gbp"));
                putNum(o, "eur_24h_change", chg);
                putNum(o, "gbp_24h_change", chg);
            }
            coins.put(id, o.put("updated", now).put("source", "Blockchair"));
        }
        if (!coins.has("bitcoin")) throw new Exception("returned no data");
        return coins;
    }

    /* Bitcoin's USD price about 24 hours ago (hourly history), cached for 30 minutes. */
    private static double dayAgo(JSONObject rec) {
        long now = System.currentTimeMillis();
        JSONObject m = rec.optJSONObject("mempoolDayAgo");
        if (m != null && now - m.optLong("fetched") < HISTORY_MAX_AGE_MS) return m.optDouble("usd");
        try {
            JSONArray prices = get(MEMPOOL_HISTORY_URL + (now / 1000 - 86400)).optJSONArray("prices");
            JSONObject p = prices == null ? null : prices.optJSONObject(0);
            if (p != null && p.optDouble("USD") > 0) {
                rec.put("mempoolDayAgo", new JSONObject().put("usd", p.optDouble("USD")).put("fetched", now));
            }
        } catch (Exception e) {
            /* no 24h change this time; the price itself still shows */
        }
        m = rec.optJSONObject("mempoolDayAgo");
        return m == null ? Double.NaN : m.optDouble("usd");
    }

    private static JSONObject mempool(JSONObject rec) throws Exception {
        JSONObject d = get(MEMPOOL_URL);
        double usd = d.optDouble("USD");
        if (Double.isNaN(usd)) throw new Exception("returned no data");
        double before = dayAgo(rec);
        double chg = before > 0 ? (usd - before) / before * 100 : Double.NaN;
        JSONObject o = new JSONObject();
        putNum(o, "usd", usd);
        putNum(o, "eur", d.optDouble("EUR"));
        putNum(o, "gbp", d.optDouble("GBP"));
        putNum(o, "usd_24h_change", chg);
        putNum(o, "eur_24h_change", chg);
        putNum(o, "gbp_24h_change", chg);
        o.put("updated", System.currentTimeMillis()).put("source", "mempool.space");
        return new JSONObject().put("bitcoin", o);
    }

    /* JSON can't hold NaN; leave the key out instead. */
    private static void putNum(JSONObject o, String k, double v) throws JSONException {
        if (!Double.isNaN(v) && !Double.isInfinite(v)) o.put(k, v);
    }

    private static JSONObject get(String url) throws Exception {
        HttpURLConnection con = (HttpURLConnection) new URL(url).openConnection();
        con.setConnectTimeout(TIMEOUT_MS);
        con.setReadTimeout(TIMEOUT_MS);
        con.setUseCaches(false);
        con.setRequestProperty("Accept", "application/json");
        try {
            int code = con.getResponseCode();
            if (code != 200) throw new Exception("HTTP " + code);
            try (InputStream in = con.getInputStream()) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                return new JSONObject(out.toString("UTF-8"));
            }
        } finally {
            con.disconnect();
        }
    }

    private static String message(Exception e) {
        return e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
    }

    private static String join(List<String> parts) {
        StringBuilder b = new StringBuilder();
        for (String p : parts) {
            if (b.length() > 0) b.append("; ");
            b.append(p);
        }
        return b.toString();
    }
}

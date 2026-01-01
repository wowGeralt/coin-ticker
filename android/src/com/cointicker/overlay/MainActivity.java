package com.cointicker.overlay;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.inputmethod.EditorInfo;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.text.Collator;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

/*
 * Settings screen: the Android copy of the extension's popup (extension/popup.html + popup.js).
 * Built in code, without layout files or support libraries, to keep the app small.
 *
 * Every change is saved straight away; OverlayService listens and updates the box.
 * "This site" from the extension is "the chosen app" here. Holding the box in another app opens
 * this screen with that app already chosen.
 */
public class MainActivity extends Activity implements SharedPreferences.OnSharedPreferenceChangeListener {
    static final String EXTRA_APP = "app";

    private static final String[][] SWATCHES = {
        {"#ffffff", "White"}, {"#000000", "Black"}, {"#f7931a", "Bitcoin orange"}, {"#ff6600", "Monero orange"},
        {"#9ca3af", "Grey"}, {"#16181d", "Dark"}, {"#22c55e", "Green"}, {"#3b82f6", "Blue"}
    };
    private static final String[] INTERVAL_LABELS = {"30 seconds", "1 minute", "2 minutes", "5 minutes", "10 minutes", "30 minutes"};

    private JSONObject s;
    private String app;              /* package of the app chosen for per-app settings, or null */
    private boolean styleForApp;     /* style changes apply to the chosen app only */
    private boolean saving;          /* ignore our own change events */

    private ScrollView scroll;
    private LinearLayout page;
    private TextView nowSym, nowPrice, nowChange, nowMeta;
    private int bg, card, fg, muted, line;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        takeApp(getIntent());

        boolean night = (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        bg = night ? 0xff121316 : 0xfff6f7f9;
        card = night ? 0xff1f232a : 0xffffffff;
        fg = night ? 0xfff3f4f6 : 0xff16181d;
        muted = night ? 0xffa3a9b6 : 0xff5b6170;
        line = night ? 0xff2a2e36 : 0xffe5e7eb;

        scroll = new ScrollView(this);
        scroll.setBackgroundColor(bg);
        scroll.setClipToPadding(false);
        page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(dp(16), dp(12), dp(16), dp(32));
        scroll.addView(page);
        setContentView(scroll);
        setupBars(night);
    }

    /* Android 15+ draws apps edge to edge, so keep the content clear of the status bar, navigation bar and keyboard. */
    @SuppressWarnings("deprecation")
    private void setupBars(boolean night) {
        getWindow().setStatusBarColor(bg);
        getWindow().setNavigationBarColor(bg);
        if (Build.VERSION.SDK_INT >= 30) {
            int light = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
            getWindow().getInsetsController().setSystemBarsAppearance(night ? 0 : light, light);
            scroll.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
                public WindowInsets onApplyWindowInsets(View v, WindowInsets in) {
                    Insets bars = in.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                    Insets ime = in.getInsets(WindowInsets.Type.ime());
                    v.setPadding(bars.left, bars.top, bars.right, Math.max(bars.bottom, ime.bottom));
                    return in;
                }
            });
        } else if (!night) {
            getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        takeApp(intent);
    }

    private void takeApp(Intent intent) {
        String a = intent == null ? null : intent.getStringExtra(EXTRA_APP);
        if (a != null && !a.equals(getPackageName())) {
            app = a;
            styleForApp = false;
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        s = Store.settings(this);
        Store.prefs(this).registerOnSharedPreferenceChangeListener(this);
        rebuild();
        OverlayService.sync(this);   /* e.g. after the overlay permission was just granted */
        /* Show which alerts went off with a 🔔 first, then mark them seen (removes the bell from the box). */
        page.postDelayed(markSeen, 3000);
    }

    @Override
    protected void onPause() {
        page.removeCallbacks(markSeen);
        Store.prefs(this).unregisterOnSharedPreferenceChangeListener(this);
        super.onPause();
    }

    private final Runnable markSeen = new Runnable() {
        public void run() {
            JSONArray a = s.optJSONArray("alerts");
            boolean changed = false;
            for (int i = 0; i < a.length(); i++) {
                JSONObject x = a.optJSONObject(i);
                if (!x.optBoolean("seen")) {
                    try { x.put("seen", true); } catch (JSONException e) { throw new IllegalStateException(e); }
                    changed = true;
                }
            }
            if (changed) save(false);
        }
    };

    @Override
    public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        rebuild();
        OverlayService.sync(this);
    }

    @Override
    public void onSharedPreferenceChanged(SharedPreferences p, String key) {
        if (saving) return;
        if (Store.KEY_RECORD.equals(key)) {
            showNow();
        } else {
            /* changed by the box (dragged), the notification or tile (hidden / shown), or an alert going off */
            s = Store.settings(this);
            rebuild();
            page.removeCallbacks(markSeen);
            page.postDelayed(markSeen, 3000);
        }
    }

    /* Saves the settings. runState: the box or notification was switched on or off. */
    private void save(boolean runState) {
        saving = true;
        Store.save(this, s);
        saving = false;
        if (runState) OverlayService.sync(this);
    }

    private void set(String key, Object value) {
        try { s.put(key, value); } catch (JSONException e) { throw new IllegalStateException(e); }
    }

    /* Same rules as saveStyle() in popup.js: the chosen app's style, else this coin's, else the main one. */
    private void saveStyle(String key, Object value) {
        try {
            if (styleForApp && app != null) layer("appStyles", app).put(key, value);
            else if (s.optBoolean("styleByCoin")) layer("coinStyles", s.optString("coin")).put(key, value);
            else s.put(key, value);
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
        save(false);
    }

    private JSONObject layer(String mapKey, String id) throws JSONException {
        JSONObject m = s.getJSONObject(mapKey);
        JSONObject o = m.optJSONObject(id);
        if (o == null) {
            o = new JSONObject();
            m.put(id, o);
        }
        return o;
    }

    private void rebuildLater() {
        page.post(new Runnable() { public void run() { rebuild(); } });
    }

    /* ---------- page ---------- */

    private void rebuild() {
        final int y = scroll.getScrollY();
        page.removeAllViews();
        buildNow();
        buildPermissions();
        buildShow();
        buildSource();
        buildAlerts();
        buildStyle();
        buildDisplay();
        buildApps();
        buildBackup();
        buildFooter();
        showNow();
        scroll.post(new Runnable() { public void run() { scroll.scrollTo(0, y); } });
    }

    private void buildNow() {
        LinearLayout c = card(null);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setBaselineAligned(true);
        nowSym = text("", 14, muted);
        nowPrice = text("…", 30, fg);
        nowPrice.setTypeface(Typeface.DEFAULT_BOLD);
        nowChange = text("", 15, fg);
        row.addView(nowSym);
        row.addView(nowPrice, marginStart(dp(8)));
        row.addView(nowChange, marginStart(dp(10)));
        c.addView(row);
        LinearLayout meta = new LinearLayout(this);
        meta.setOrientation(LinearLayout.HORIZONTAL);
        meta.setGravity(Gravity.CENTER_VERTICAL);
        nowMeta = text("", 13, muted);
        meta.addView(nowMeta, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        Button refresh = flatButton("Refresh", new View.OnClickListener() {
            public void onClick(View v) {
                nowMeta.setText("Refreshing…");
                refreshNow();
            }
        });
        meta.addView(refresh);
        c.addView(meta);
    }

    private void refreshNow() {
        if (Store.shouldRun(s)) {
            try {
                startForegroundService(new Intent(this, OverlayService.class).setAction(OverlayService.ACTION_REFRESH));
                return;
            } catch (RuntimeException e) {
                /* fall through and fetch here */
            }
        }
        final android.content.Context appContext = getApplicationContext();
        new Thread(new Runnable() { public void run() { Fetcher.refresh(appContext, "force"); } }).start();
    }

    private void showNow() {
        if (nowPrice == null) return;
        JSONObject rec = Store.record(this);
        Store.Quote q = Store.quote(rec, s);
        nowSym.setText(Store.COIN_SYMBOLS[Store.indexOf(Store.COINS, s.optString("coin"))]);
        nowPrice.setText(q != null ? Store.formatPrice(q.price, s.optString("currency"), false) : "…");
        if (q != null && !Double.isNaN(q.change)) {
            nowChange.setText(Store.formatChange(q.change));
            nowChange.setTextColor(q.change >= 0 ? 0xff16a34a : 0xffdc2626);
        } else {
            nowChange.setText("");
        }
        String meta;
        if (q != null) {
            meta = "Updated " + Store.timeAgo(q.updated) + " from " + q.source
                + (Store.isStale(q, s) ? " · may be out of date" : "");
        } else {
            meta = rec.isNull("error") ? "No price yet" : "Could not load price: " + rec.optString("error");
        }
        nowMeta.setText(meta);
    }

    private void buildPermissions() {
        if (!Settings.canDrawOverlays(this)) {
            LinearLayout c = card(null);
            c.addView(text("To show the price over other apps, Coin Ticker needs \"Display over other apps\".", 15, fg));
            c.addView(button("Allow display over other apps", new View.OnClickListener() {
                public void onClick(View v) {
                    open(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + getPackageName())));
                }
            }));
        }
        if (Build.VERSION.SDK_INT >= 33
            && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            LinearLayout c = card(null);
            c.addView(text("Allow notifications to see the price in the notification bar. The box works without it.", 15, fg));
            c.addView(button("Allow notifications", new View.OnClickListener() {
                public void onClick(View v) {
                    requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
                }
            }));
        }
    }

    private void buildShow() {
        LinearLayout c = card("Show");
        toggle(c, "Show the price box over other apps", s.optBoolean("enabled"), new Consumer<Boolean>() {
            public void accept(Boolean on) { set("enabled", on); save(true); }
        });
        toggle(c, "Show the price in the notification", s.optBoolean("badge"), new Consumer<Boolean>() {
            public void accept(Boolean on) { set("badge", on); save(true); }
        });
        note(c, "Android needs a notification while the box is on. With this switch on, it shows the price.");
        note(c, "Quick show/hide: swipe down from the top of the screen, tap the pencil (Edit) in Quick Settings, "
            + "and drag the Coin Ticker tile in. Then one tap shows or hides the box.");
        if (Build.VERSION.SDK_INT >= 33) {
            c.addView(flatButton("Add the Quick Settings tile", new View.OnClickListener() {
                public void onClick(View v) { addTile(); }
            }));
        }
    }

    /* Android 13+ can offer to add the tile in one step. */
    private void addTile() {
        if (Build.VERSION.SDK_INT < 33) return;
        android.app.StatusBarManager sbm = getSystemService(android.app.StatusBarManager.class);
        sbm.requestAddTileService(new android.content.ComponentName(this, ToggleTile.class), "Coin Ticker",
            android.graphics.drawable.Icon.createWithResource(this, R.drawable.ic_stat), getMainExecutor(),
            new Consumer<Integer>() {
                public void accept(Integer result) {
                    if (result == android.app.StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED) {
                        toast("The tile is already in Quick Settings.");
                    }
                }
            });
    }

    /* ---------- price alerts ---------- */

    private void buildAlerts() {
        LinearLayout c = card("Price alerts");
        final String coin = s.optString("coin");
        final String cur = s.optString("currency");
        final String sym = Store.COIN_SYMBOLS[Store.indexOf(Store.COINS, coin)];
        note(c, "Get a notification when " + sym + " reaches a price, in " + cur.toUpperCase(Locale.ROOT)
            + ". Change the coin or currency above for other alerts. Alerts work even when the box is hidden.");

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        final EditText price = new EditText(this);
        price.setHint("bitcoin".equals(coin) ? "60,000" : "400");
        price.setTextColor(fg);
        price.setHintTextColor(muted);
        price.setSingleLine(true);
        price.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        price.setImeOptions(EditorInfo.IME_ACTION_DONE);
        price.setContentDescription("Alert price for " + sym);
        row.addView(price, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        final View.OnClickListener add = new View.OnClickListener() {
            public void onClick(View v) { addAlert(price, coin, cur); }
        };
        row.addView(button("Add alert", add), marginStart(dp(8)));
        price.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            public boolean onEditorAction(TextView v, int actionId, KeyEvent event) {
                add.onClick(v);
                return true;
            }
        });
        c.addView(row, topMargin(dp(6)));

        JSONArray alerts = s.optJSONArray("alerts");
        for (int i = 0; i < alerts.length(); i++) {
            final JSONObject a = alerts.optJSONObject(i);
            String label;
            int color = fg;
            if (a.optBoolean("active")) {
                label = Store.formatAlert(a) + " · waiting";
            } else {
                label = (a.optBoolean("seen") ? "" : "🔔 ") + Store.formatAlert(a) + " · reached "
                    + Store.formatPrice(a.optDouble("triggeredPrice"), a.optString("currency"), false)
                    + " " + Store.timeAgo(a.optLong("triggeredAt"));
                if (a.optBoolean("seen")) color = muted;
            }
            LinearLayout r = new LinearLayout(this);
            r.setOrientation(LinearLayout.HORIZONTAL);
            r.setGravity(Gravity.CENTER_VERTICAL);
            r.addView(text(label, 14, color), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            if (!a.optBoolean("active")) {
                r.addView(flatButton("Re-arm", new View.OnClickListener() {
                    public void onClick(View v) { rearmAlert(a.optString("id")); }
                }));
            }
            r.addView(flatButton("Remove", new View.OnClickListener() {
                public void onClick(View v) { removeAlert(a.optString("id")); }
            }));
            c.addView(r, topMargin(dp(2)));
        }
    }

    /* "60,000", "$60000", "59 500.50" -> number; anything else -> NaN. Commas are thousands. */
    private static double parsePrice(String text) {
        String t = text.replaceAll("[\\s,$€£]", "");
        return t.matches("\\d+(\\.\\d+)?") ? Double.parseDouble(t) : Double.NaN;
    }

    /* A new alert; its direction depends on whether the target is above or below the current price. */
    private JSONObject newAlert(String coin, String cur, double target) throws JSONException {
        Store.Quote q = Store.quote(Store.record(this), s, coin, cur);
        if (q == null) return null;
        return new JSONObject()
            .put("id", "a" + Long.toString(System.currentTimeMillis(), 36) + Integer.toString((int) (Math.random() * 1296), 36))
            .put("coin", coin).put("currency", cur).put("price", target)
            .put("direction", target >= q.price ? "above" : "below")
            .put("active", true).put("triggeredAt", 0).put("triggeredPrice", 0).put("seen", true);
    }

    private void addAlert(EditText input, String coin, String cur) {
        double target = parsePrice(input.getText().toString());
        if (!(target > 0)) {
            input.setError("Type a price, like 60000");
            return;
        }
        if (s.optJSONArray("alerts").length() >= Store.MAX_ALERTS) {
            toast("You have " + Store.MAX_ALERTS + " alerts. Remove some first.");
            return;
        }
        try {
            JSONObject a = newAlert(coin, cur, target);
            if (a == null) {
                toast("Wait for the current price to load, then try again.");
                return;
            }
            s.optJSONArray("alerts").put(a);
            save(true);   /* the service also runs just for alerts */
            toast("You'll be told once when " + Store.formatAlert(a).replaceFirst(" (above|below) ", " goes $1 ") + ".");
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
        if (Build.VERSION.SDK_INT >= 33
            && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 2);
        }
        rebuild();
    }

    private void rearmAlert(String id) {
        JSONArray a = s.optJSONArray("alerts");
        try {
            for (int i = 0; i < a.length(); i++) {
                JSONObject x = a.getJSONObject(i);
                if (!id.equals(x.optString("id"))) continue;
                JSONObject fresh = newAlert(x.optString("coin"), x.optString("currency"), x.optDouble("price"));
                if (fresh == null) { toast("Wait for the current price to load, then try again."); return; }
                a.put(i, fresh.put("id", id));
            }
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
        save(true);
        rebuild();
    }

    private void removeAlert(String id) {
        JSONArray a = s.optJSONArray("alerts");
        JSONArray out = new JSONArray();
        for (int i = 0; i < a.length(); i++) if (!id.equals(a.optJSONObject(i).optString("id"))) out.put(a.optJSONObject(i));
        set("alerts", out);
        save(true);   /* the service may no longer be needed */
        rebuild();
    }

    private void toast(String t) {
        android.widget.Toast.makeText(this, t, android.widget.Toast.LENGTH_LONG).show();
    }

    private void buildSource() {
        LinearLayout c = card("Price");
        String[] coins = new String[Store.COINS.length];
        for (int i = 0; i < coins.length; i++) coins[i] = Store.COIN_LABELS[i] + " (" + Store.COIN_SYMBOLS[i] + ")";
        choice(c, "Coin", coins, Store.indexOf(Store.COINS, s.optString("coin")), new IntConsumer() {
            public void accept(int i) { set("coin", Store.COINS[i]); save(false); rebuildLater(); }
        });
        String[] curs = new String[Store.CURRENCIES.length];
        for (int i = 0; i < curs.length; i++) curs[i] = Store.CURRENCY_LABELS[i] + " (" + Store.CURRENCIES[i].toUpperCase(Locale.ROOT) + ")";
        choice(c, "Currency", curs, Store.indexOf(Store.CURRENCIES, s.optString("currency")), new IntConsumer() {
            public void accept(int i) { set("currency", Store.CURRENCIES[i]); save(false); }
        });
        choice(c, "Price source", Store.SOURCE_LABELS, Store.indexOf(Store.SOURCES, s.optString("source")), new IntConsumer() {
            public void accept(int i) { set("source", Store.SOURCES[i]); save(false); rebuildLater(); }
        });
        int iv = Store.indexOf(Store.INTERVALS, s.optInt("interval"));
        choice(c, "Update every", INTERVAL_LABELS, iv < 0 ? 1 : iv, new IntConsumer() {
            public void accept(int i) { set("interval", Store.INTERVALS[i]); save(false); rebuildLater(); }
        });
        String n = Store.SOURCE_NOTES[Store.indexOf(Store.SOURCES, s.optString("source"))];
        if ("blockchair".equals(s.optString("source")) && s.optInt("interval") < 60) n += " Your 30-second setting acts as 1 minute.";
        note(c, n);
    }

    private void buildStyle() {
        LinearLayout c = card("Look");
        if (app != null) {
            String label = appLabel(app);
            choice(c, "Style changes apply to", new String[]{"All apps", "Only " + label}, styleForApp ? 1 : 0, new IntConsumer() {
                public void accept(int i) { styleForApp = i == 1; rebuildLater(); }
            });
        }
        check(c, "Separate style for each coin", s.optBoolean("styleByCoin"), new Consumer<Boolean>() {
            public void accept(Boolean on) { set("styleByCoin", on); save(false); rebuildLater(); }
        });
        String coinLabel = Store.COIN_LABELS[Store.indexOf(Store.COINS, s.optString("coin"))];
        int ownStyles = s.optJSONObject("appStyles").length();
        if (styleForApp && app != null) {
            note(c, "Changes apply only in " + appLabel(app) + ".");
            if (s.optJSONObject("appStyles").has(app)) {
                c.addView(flatButton("Use the shared style in " + appLabel(app), new View.OnClickListener() {
                    public void onClick(View v) {
                        s.optJSONObject("appStyles").remove(app);
                        save(false);
                        rebuild();
                    }
                }));
            }
        } else if (s.optBoolean("styleByCoin")) {
            note(c, "Changes apply to " + coinLabel + ". Switch the coin above to style the other one.");
        } else {
            note(c, "Changes apply everywhere" + (ownStyles > 0 ? ", except " + ownStyles + " app(s) with their own style." : ".")
                + (app == null ? " To style one app on its own, choose it under Apps." : ""));
        }

        JSONObject look = Store.effectiveStyle(s, s.optString("coin"), styleForApp ? app : null);
        final int size = look.optInt("fontSize", 16);
        slider(c, "Size", 10, 48, Math.min(48, Math.max(10, size)), new SliderLabel() {
            public String label(int v) { return v + " sp"; }
        }, new IntConsumer() {
            public void accept(int v) { saveStyle("fontSize", v); }
        });
        choice(c, "Font", Store.FONT_LABELS, Math.max(0, Store.indexOf(Store.FONTS, look.optString("fontFamily"))), new IntConsumer() {
            public void accept(int i) { saveStyle("fontFamily", Store.FONTS[i]); }
        });
        int w = Store.indexOf(Store.WEIGHTS, look.optInt("fontWeight", 600));
        choice(c, "Weight", Store.WEIGHT_LABELS, w < 0 ? 1 : w, new IntConsumer() {
            public void accept(int i) { saveStyle("fontWeight", Store.WEIGHTS[i]); }
        });
        colorField(c, "Text colour", "textColor", look.optString("textColor"));
        colorField(c, "Background", "bgColor", look.optString("bgColor"));
        int opacity = (int) Math.round(look.optDouble("opacity", 0.9) * 20);
        slider(c, "Background opacity", 0, 20, opacity, new SliderLabel() {
            public String label(int v) { return (v * 5) + "%"; }
        }, new IntConsumer() {
            public void accept(int v) { saveStyle("opacity", v / 20.0); }
        });
    }

    private void buildDisplay() {
        LinearLayout c = card("Show in the box");
        check(c, "Bitcoin and Monero together", s.optBoolean("showBoth"), new Consumer<Boolean>() {
            public void accept(Boolean on) { set("showBoth", on); save(false); }
        });
        check(c, "Coin label (BTC / XMR)", s.optBoolean("showSymbol"), new Consumer<Boolean>() {
            public void accept(Boolean on) { set("showSymbol", on); save(false); }
        });
        check(c, "24-hour change", s.optBoolean("showChange"), new Consumer<Boolean>() {
            public void accept(Boolean on) { set("showChange", on); save(false); }
        });
        check(c, "Short format ($59.6K)", s.optBoolean("compact"), new Consumer<Boolean>() {
            public void accept(Boolean on) { set("compact", on); save(false); }
        });
    }

    private void buildApps() {
        LinearLayout c = card("Apps");
        note(c, "Hide the box in some apps, or give an app its own position or style. "
            + "Tip: hold the box in any app to open these settings for that app.");
        if (!Store.usageAccess(this)) {
            note(c, "Per-app settings need \"Usage access\", so Coin Ticker can tell which app is in front. "
                + "It only checks the name of the app in front, every 1.5 seconds while the screen is on, and only while you have per-app settings.");
            c.addView(button("Allow usage access", new View.OnClickListener() {
                public void onClick(View v) { open(new Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)); }
            }));
        }

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        TextView name = text(app == null ? "No app chosen" : appLabel(app), 16, fg);
        name.setTypeface(Typeface.DEFAULT_BOLD);
        row.addView(name, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        row.addView(flatButton(app == null ? "Choose app" : "Change", new View.OnClickListener() {
            public void onClick(View v) { pickApp(); }
        }));
        c.addView(row, topMargin(dp(8)));

        if (app != null) {
            final String label = appLabel(app);
            final boolean hidden = Store.contains(s.optJSONArray("hiddenApps"), app);
            c.addView(button(hidden ? "Show in " + label : "Hide in " + label, new View.OnClickListener() {
                public void onClick(View v) {
                    JSONArray list = s.optJSONArray("hiddenApps");
                    set("hiddenApps", hidden ? Store.without(list, app) : list.put(app));
                    save(false);
                    rebuild();
                }
            }));
            check(c, "Remember a separate position in " + label, s.optJSONObject("appPositions").has(app), new Consumer<Boolean>() {
                public void accept(Boolean on) {
                    try {
                        JSONObject m = s.getJSONObject("appPositions");
                        if (on) m.put(app, new JSONObject(s.getJSONObject("pos").toString()));
                        else m.remove(app);
                    } catch (JSONException e) {
                        throw new IllegalStateException(e);
                    }
                    save(false);
                }
            });
            if (!styleForApp) {
                c.addView(flatButton("Change the style in " + label + " only", new View.OnClickListener() {
                    public void onClick(View v) { styleForApp = true; rebuild(); }
                }));
            }
        }

        /*
         * Only APP_LIST_LIMIT hidden apps show until "Show N more" is tapped, so a long list
         * doesn't push the rest of the screen far down. The chosen app comes first.
         */
        JSONArray hiddenList = s.optJSONArray("hiddenApps");
        if (hiddenList.length() > 0) {
            TextView h = text("Hidden in", 13, muted);
            c.addView(h, topMargin(dp(12)));
            List<String> pkgs = new ArrayList<>();
            for (int i = 0; i < hiddenList.length(); i++) {
                String p = hiddenList.optString(i);
                if (p.equals(app)) pkgs.add(0, p); else pkgs.add(p);
            }
            int shown = showAllApps ? pkgs.size() : Math.min(pkgs.size(), APP_LIST_LIMIT);
            for (int i = 0; i < shown; i++) {
                final String pkg = pkgs.get(i);
                LinearLayout r = new LinearLayout(this);
                r.setOrientation(LinearLayout.HORIZONTAL);
                r.setGravity(Gravity.CENTER_VERTICAL);
                r.addView(text(appLabel(pkg), 15, fg), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
                r.addView(flatButton("Show", new View.OnClickListener() {
                    public void onClick(View v) {
                        set("hiddenApps", Store.without(s.optJSONArray("hiddenApps"), pkg));
                        save(false);
                        rebuild();
                    }
                }));
                c.addView(r);
            }
            int extra = pkgs.size() - APP_LIST_LIMIT;
            if (extra > 0) {
                c.addView(flatButton(showAllApps ? "Show fewer" : "Show " + extra + " more", new View.OnClickListener() {
                    public void onClick(View v) { showAllApps = !showAllApps; rebuild(); }
                }));
            }
        }
    }

    private static final int APP_LIST_LIMIT = 10;
    private boolean showAllApps;

    /* ---------- back up and share (same file format as the extension) ---------- */

    private static final int REQ_SAVE = 10, REQ_OPEN = 11;
    private boolean exportApps = true, exportAlerts = true, keepPosition = true;
    private String pendingExport;   /* text waiting to be written to the file the user picked */

    private void buildBackup() {
        LinearLayout c = card("Back up and share");
        note(c, "Save your setup to a file, or send it to a friend so their box looks like yours. "
            + "The file only holds your choices. It works with the browser extension too.");
        check(c, "Include app settings (hidden apps, app positions and styles)", exportApps, new Consumer<Boolean>() {
            public void accept(Boolean on) { exportApps = on; }
        });
        check(c, "Include price alerts", exportAlerts, new Consumer<Boolean>() {
            public void accept(Boolean on) { exportAlerts = on; }
        });
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.addView(button("Share…", new View.OnClickListener() {
            public void onClick(View v) {
                Intent send = new Intent(Intent.ACTION_SEND).setType("text/plain")
                    .putExtra(Intent.EXTRA_SUBJECT, "Coin Ticker settings")
                    .putExtra(Intent.EXTRA_TEXT, exportText());
                open(Intent.createChooser(send, "Share Coin Ticker settings"));
            }
        }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        row.addView(button("Save to file", new View.OnClickListener() {
            public void onClick(View v) {
                pendingExport = exportText();
                String day = new java.text.SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new java.util.Date());
                Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("application/json").putExtra(Intent.EXTRA_TITLE, "coin-ticker-settings-" + day + ".json");
                startForResult(i, REQ_SAVE);
            }
        }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        c.addView(row, topMargin(dp(6)));

        TextView h = text("Import", 13, muted);
        c.addView(h, topMargin(dp(12)));
        check(c, "Keep my own box position (screens differ)", keepPosition, new Consumer<Boolean>() {
            public void accept(Boolean on) { keepPosition = on; }
        });
        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        row2.addView(button("Open file…", new View.OnClickListener() {
            public void onClick(View v) {
                Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
                    .putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"application/json", "text/plain", "application/octet-stream"});
                startForResult(i, REQ_OPEN);
            }
        }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        row2.addView(button("Paste copied text", new View.OnClickListener() {
            public void onClick(View v) {
                android.content.ClipboardManager cm = getSystemService(android.content.ClipboardManager.class);
                android.content.ClipData clip = cm == null ? null : cm.getPrimaryClip();
                CharSequence t = clip != null && clip.getItemCount() > 0 ? clip.getItemAt(0).coerceToText(MainActivity.this) : null;
                if (t == null || t.length() == 0) {
                    toast("Nothing copied. Copy the settings text a friend sent you first.");
                    return;
                }
                importText(t.toString());
            }
        }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        c.addView(row2, topMargin(dp(4)));
    }

    private String exportText() {
        String version = "";
        try {
            version = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (PackageManager.NameNotFoundException e) {
            /* can't happen for our own package */
        }
        try {
            return Store.exportJson(s, exportApps, exportAlerts, version);
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    private void startForResult(Intent i, int code) {
        try {
            startActivityForResult(i, code);
        } catch (RuntimeException e) {
            toast("This phone has no file picker. Use Share or Paste instead.");
        }
    }

    @Override
    protected void onActivityResult(int code, int result, Intent data) {
        super.onActivityResult(code, result, data);
        if (result != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        if (code == REQ_SAVE && pendingExport != null) {
            try (java.io.OutputStream out = getContentResolver().openOutputStream(uri, "wt")) {
                if (out == null) throw new java.io.IOException("no file");
                out.write((pendingExport + "\n").getBytes("UTF-8"));
                toast("Settings saved.");
            } catch (Exception e) {
                toast("Could not save the file.");
            }
            pendingExport = null;
        } else if (code == REQ_OPEN) {
            try (java.io.InputStream in = getContentResolver().openInputStream(uri)) {
                if (in == null) throw new java.io.IOException("no file");
                java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream();
                byte[] b = new byte[8192];
                int n;
                while ((n = in.read(b)) > 0) {
                    buf.write(b, 0, n);
                    if (buf.size() > 200000) break;
                }
                importText(buf.toString("UTF-8"));
            } catch (Exception e) {
                toast("Could not read that file.");
            }
        }
    }

    private void importText(String text) {
        JSONObject next = Store.settings(this);
        int[] r;
        try {
            r = Store.importInto(next, text, keepPosition);
        } catch (IllegalArgumentException e) {
            new AlertDialog.Builder(this).setMessage(e.getMessage()).setPositiveButton("OK", null).show();
            return;
        } catch (JSONException e) {
            toast("Import failed.");
            return;
        }
        s = next;
        save(true);
        rebuild();
        new AlertDialog.Builder(this)
            .setMessage("Imported " + r[0] + " settings"
                + (r[1] == 0 ? "." : r[1] == 1 ? ". 1 invalid one was skipped." : ". " + r[1] + " invalid ones were skipped."))
            .setPositiveButton("OK", null).show();
    }

    private void buildFooter() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.addView(button("Reset position", new View.OnClickListener() {
            public void onClick(View v) {
                try {
                    s.put("pos", Store.defaults().getJSONObject("pos"));
                    if (app != null && s.getJSONObject("appPositions").has(app)) {
                        s.getJSONObject("appPositions").put(app, Store.defaults().getJSONObject("pos"));
                    }
                } catch (JSONException e) {
                    throw new IllegalStateException(e);
                }
                save(false);
            }
        }), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        row.addView(flatButton("Reset all settings", new View.OnClickListener() {
            public void onClick(View v) {
                new AlertDialog.Builder(MainActivity.this)
                    .setMessage("Reset every setting, including hidden apps and per-app styles?")
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Reset", new DialogInterface.OnClickListener() {
                        public void onClick(DialogInterface d, int which) {
                            saving = true;
                            Store.reset(MainActivity.this);
                            saving = false;
                            s = Store.settings(MainActivity.this);
                            styleForApp = false;
                            rebuild();
                            OverlayService.sync(MainActivity.this);
                        }
                    })
                    .show();
            }
        }));
        page.addView(row, topMargin(dp(20)));

        String version = "";
        try {
            version = " Version " + getPackageManager().getPackageInfo(getPackageName(), 0).versionName + ".";
        } catch (PackageManager.NameNotFoundException e) {
            /* can't happen for our own package */
        }
        TextView fine = text("Tap the box for details, hold it to open these settings, drag it to move it. "
            + "If the chosen source fails, the others are used as backups." + version, 13, muted);
        page.addView(fine, topMargin(dp(12)));
    }

    /* ---------- choosing an app ---------- */

    private void pickApp() {
        final PackageManager pm = getPackageManager();
        Intent launcher = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        Set<String> seen = new HashSet<>();
        final List<String[]> apps = new ArrayList<>();   /* {package, label} */
        for (ResolveInfo r : pm.queryIntentActivities(launcher, 0)) {
            String pkg = r.activityInfo.packageName;
            if (pkg.equals(getPackageName()) || !seen.add(pkg)) continue;
            apps.add(new String[]{pkg, String.valueOf(r.loadLabel(pm))});
        }
        final Collator collator = Collator.getInstance();
        Collections.sort(apps, new Comparator<String[]>() {
            public int compare(String[] a, String[] b) {
                boolean sa = hasOwnSettings(a[0]), sb = hasOwnSettings(b[0]);
                if (sa != sb) return sa ? -1 : 1;     /* apps with their own settings first */
                return collator.compare(a[1], b[1]);
            }
        });
        String[] names = new String[apps.size()];
        for (int i = 0; i < names.length; i++) names[i] = (hasOwnSettings(apps.get(i)[0]) ? "• " : "") + apps.get(i)[1];
        new AlertDialog.Builder(this)
            .setTitle("Choose an app")
            .setItems(names, new DialogInterface.OnClickListener() {
                public void onClick(DialogInterface d, int which) {
                    app = apps.get(which)[0];
                    styleForApp = false;
                    rebuild();
                }
            })
            .setNegativeButton("Cancel", null)
            .show();
    }

    private boolean hasOwnSettings(String pkg) {
        return Store.contains(s.optJSONArray("hiddenApps"), pkg)
            || s.optJSONObject("appStyles").has(pkg)
            || s.optJSONObject("appPositions").has(pkg);
    }

    private String appLabel(String pkg) {
        try {
            PackageManager pm = getPackageManager();
            ApplicationInfo info = pm.getApplicationInfo(pkg, 0);
            return String.valueOf(pm.getApplicationLabel(info));
        } catch (PackageManager.NameNotFoundException e) {
            return pkg;
        }
    }

    private void open(Intent i) {
        try {
            startActivity(i);
        } catch (RuntimeException e) {
            startActivity(new Intent(Settings.ACTION_SETTINGS));
        }
    }

    /* ---------- small view helpers ---------- */

    private int dp(float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }

    private LinearLayout.LayoutParams marginStart(int px) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p.setMarginStart(px);
        return p;
    }

    private LinearLayout.LayoutParams topMargin(int px) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p.topMargin = px;
        return p;
    }

    private TextView text(CharSequence t, float sp, int color) {
        TextView v = new TextView(this);
        v.setText(t);
        v.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        v.setTextColor(color);
        return v;
    }

    private void note(LinearLayout parent, String t) {
        parent.addView(text(t, 13, muted), topMargin(dp(6)));
    }

    private LinearLayout card(String title) {
        if (title != null) {
            TextView h = text(title.toUpperCase(Locale.ROOT), 12, muted);
            h.setTypeface(Typeface.DEFAULT_BOLD);
            h.setLetterSpacing(0.06f);
            page.addView(h, topMargin(dp(20)));
        }
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(card);
        shape.setCornerRadius(dp(12));
        shape.setStroke(Math.max(1, dp(1) / 2), line);
        c.setBackground(shape);
        c.setPadding(dp(16), dp(12), dp(16), dp(12));
        page.addView(c, topMargin(dp(title != null ? 6 : 10)));
        return c;
    }

    private Button button(String label, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setOnClickListener(l);
        return b;
    }

    private Button flatButton(String label, View.OnClickListener l) {
        Button b = new Button(this, null, android.R.attr.borderlessButtonStyle);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextColor(0xfff7931a);
        b.setOnClickListener(l);
        return b;
    }

    private void toggle(LinearLayout parent, String label, boolean on, final Consumer<Boolean> onChange) {
        Switch sw = new Switch(this);
        sw.setText(label);
        sw.setTextColor(fg);
        sw.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        sw.setChecked(on);
        sw.setPadding(0, dp(8), 0, dp(8));
        sw.setOnCheckedChangeListener(checked(onChange));
        parent.addView(sw, topMargin(0));
    }

    private void check(LinearLayout parent, String label, boolean on, final Consumer<Boolean> onChange) {
        CheckBox cb = new CheckBox(this);
        cb.setText(label);
        cb.setTextColor(fg);
        cb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        cb.setChecked(on);
        cb.setOnCheckedChangeListener(checked(onChange));
        parent.addView(cb, topMargin(dp(4)));
    }

    private static CompoundButton.OnCheckedChangeListener checked(final Consumer<Boolean> onChange) {
        return new CompoundButton.OnCheckedChangeListener() {
            public void onCheckedChanged(CompoundButton b, boolean on) { onChange.accept(on); }
        };
    }

    private void choice(LinearLayout parent, String label, String[] items, int selected, final IntConsumer onPick) {
        parent.addView(text(label, 13, muted), topMargin(dp(10)));
        Spinner sp = new Spinner(this);
        ArrayAdapter<String> a = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, items);
        a.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        sp.setAdapter(a);
        sp.setSelection(Math.max(0, selected), false);
        final int[] last = {Math.max(0, selected)};
        sp.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            public void onItemSelected(AdapterView<?> p, View v, int pos, long id) {
                if (pos == last[0]) return;   /* Spinner also reports the first layout */
                last[0] = pos;
                onPick.accept(pos);
            }
            public void onNothingSelected(AdapterView<?> p) {}
        });
        parent.addView(sp, topMargin(0));
    }

    private interface SliderLabel {
        String label(int value);
    }

    private void slider(LinearLayout parent, final String label, final int min, int max, int value,
                        final SliderLabel fmt, final IntConsumer onChange) {
        final TextView t = text(label + "  " + fmt.label(value), 13, muted);
        parent.addView(t, topMargin(dp(10)));
        SeekBar bar = new SeekBar(this);
        bar.setMax(max - min);
        bar.setProgress(value - min);
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar b, int p, boolean fromUser) {
                if (!fromUser) return;
                t.setText(label + "  " + fmt.label(p + min));
                onChange.accept(p + min);
            }
            public void onStartTrackingTouch(SeekBar b) {}
            public void onStopTrackingTouch(SeekBar b) {}
        });
        parent.addView(bar, topMargin(dp(4)));
    }

    /*
     * Colour: 8 one-tap swatches plus a code box (#f93 or #F7931A).
     * Android has no built-in colour picker dialog, and these work everywhere.
     */
    private void colorField(LinearLayout parent, String label, final String key, String value) {
        parent.addView(text(label, 13, muted), topMargin(dp(12)));
        LinearLayout swatches = new LinearLayout(this);
        swatches.setOrientation(LinearLayout.HORIZONTAL);
        for (final String[] sw : SWATCHES) {
            View v = new View(this);
            GradientDrawable shape = new GradientDrawable();
            shape.setShape(GradientDrawable.OVAL);
            shape.setColor(Color.parseColor(sw[0]));
            boolean on = sw[0].equalsIgnoreCase(value);
            shape.setStroke(on ? dp(3) : dp(1), on ? 0xfff7931a : line);
            v.setBackground(shape);
            v.setContentDescription(sw[1]);
            v.setOnClickListener(new View.OnClickListener() {
                public void onClick(View x) {
                    saveStyle(key, sw[0]);
                    rebuildLater();
                }
            });
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, dp(30), 1);
            p.setMargins(dp(3), dp(4), dp(3), dp(4));
            swatches.addView(v, p);
        }
        parent.addView(swatches);

        final EditText hex = new EditText(this);
        hex.setText(value.toUpperCase(Locale.ROOT));
        hex.setTextColor(fg);
        hex.setSingleLine(true);
        hex.setTypeface(Typeface.MONOSPACE);
        hex.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS);
        hex.setFilters(new InputFilter[]{new InputFilter.LengthFilter(7)});
        hex.setImeOptions(EditorInfo.IME_ACTION_DONE);
        hex.setHint("#F7931A");
        hex.setContentDescription(label + " code, like #F7931A");
        /* Saved as soon as a full 6-digit code is typed, or on Done for the short #f93 form. */
        hex.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence t, int a, int b, int c) {}
            public void onTextChanged(CharSequence t, int a, int b, int c) {}
            public void afterTextChanged(Editable e) {
                String raw = e.toString().trim().replace("#", "");
                String n = Store.normalizeHex(e.toString());
                if (n != null && raw.length() == 6) saveStyle(key, n);
            }
        });
        hex.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            public boolean onEditorAction(TextView v, int actionId, KeyEvent event) {
                String n = Store.normalizeHex(hex.getText().toString());
                if (n != null) {
                    saveStyle(key, n);
                    rebuildLater();
                } else {
                    hex.setError("Use a code like #F7931A or #f93");
                }
                return false;
            }
        });
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(dp(140), ViewGroup.LayoutParams.WRAP_CONTENT);
        parent.addView(hex, p);
    }
}

package com.cointicker.overlay;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.app.usage.UsageEvents;
import android.app.usage.UsageStatsManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Point;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.Icon;
import android.hardware.display.DisplayManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.Display;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/*
 * Shows the floating price box over other apps and keeps prices up to date.
 *
 * Android only keeps an overlay alive inside a foreground service, and a foreground service must
 * show a notification. That notification doubles as the extension's "price on toolbar icon".
 *
 * Kept light on purpose:
 *   - one background thread for network requests, one request per refresh period
 *   - no refreshing while the screen is off; one refresh when it comes back on
 *   - checking which app is in front (for per-app settings) only runs when the user has per-app
 *     settings and has allowed "Usage access", and only while the screen is on
 */
public class OverlayService extends Service implements SharedPreferences.OnSharedPreferenceChangeListener {
    static final String ACTION_REFRESH = "com.cointicker.overlay.REFRESH";
    static final String ACTION_TOGGLE = "com.cointicker.overlay.TOGGLE";
    private static final String CHANNEL = "price";
    private static final int NOTE_ID = 1;
    private static final long APP_CHECK_MS = 1500;
    private static final long DETAIL_MS = 4000;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService net = Executors.newSingleThreadExecutor();

    private Context ui;            /* window context for the overlay (Android 11+) or the service itself */
    private WindowManager wm;
    private WindowManager.LayoutParams lp;
    private LinearLayout box, rowsView;
    private TextView detailView, bellView;
    private final List<Row> rows = new ArrayList<>();   /* one line per coin shown */

    private static final class Row {
        LinearLayout line;
        TextView sym, price, change;
    }
    private boolean added;
    private boolean screenOn = true;

    private JSONObject settings;
    private JSONObject record;
    private String currentApp;     /* package name of the app in front, when usage access is allowed */
    private long lastAppCheck;

    /*
     * Starts or stops the service to match the settings. Call after settings change outside the service.
     * Returns false if Android didn't allow starting it right now (it starts next time the app opens).
     */
    static boolean sync(Context c) {
        JSONObject s = Store.settings(c);
        Intent i = new Intent(c, OverlayService.class);
        if (Store.shouldRun(s)) {
            try {
                c.startForegroundService(i);
            } catch (RuntimeException e) {
                return false;
            }
        } else {
            c.stopService(i);
        }
        return true;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        settings = Store.settings(this);
        record = Store.record(this);

        ui = this;
        if (Build.VERSION.SDK_INT >= 30) {
            Display d = getSystemService(DisplayManager.class).getDisplay(Display.DEFAULT_DISPLAY);
            ui = createDisplayContext(d).createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null);
        }
        wm = ui.getSystemService(WindowManager.class);

        NotificationChannel ch = new NotificationChannel(CHANNEL, "Price", NotificationManager.IMPORTANCE_LOW);
        ch.setShowBadge(false);
        ch.setDescription("Keeps the price box running. Can show the price.");
        getSystemService(NotificationManager.class).createNotificationChannel(ch);

        Store.prefs(this).registerOnSharedPreferenceChangeListener(this);
        IntentFilter f = new IntentFilter();
        f.addAction(Intent.ACTION_SCREEN_ON);
        f.addAction(Intent.ACTION_SCREEN_OFF);
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(screenReceiver, f, Context.RECEIVER_NOT_EXPORTED);
        else registerReceiver(screenReceiver, f);
        screenOn = getSystemService(PowerManager.class).isInteractive();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        /* Every startForegroundService() needs a startForeground() soon after. */
        Notification n = buildNotification();
        if (Build.VERSION.SDK_INT >= 34) startForeground(NOTE_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        else startForeground(NOTE_ID, n);

        String action = intent == null ? null : intent.getAction();
        if (ACTION_REFRESH.equals(action)) {
            refresh("force");
        } else if (ACTION_TOGGLE.equals(action)) {
            JSONObject s = Store.settings(this);
            put(s, "enabled", !s.optBoolean("enabled"));
            Store.save(this, s);   /* the change listener does the rest */
            return START_STICKY;
        } else {
            refresh("auto");
        }
        if (!shouldRun()) {
            stopSelf();
            return START_NOT_STICKY;
        }
        render();
        schedule();
        startAppWatch();
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        Store.prefs(this).unregisterOnSharedPreferenceChangeListener(this);
        try { unregisterReceiver(screenReceiver); } catch (RuntimeException e) { /* not registered */ }
        main.removeCallbacksAndMessages(null);
        removeBox();
        net.shutdownNow();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onConfigurationChanged(Configuration c) {
        super.onConfigurationChanged(c);
        if (added) place();   /* rotation: keep the same relative spot */
    }

    private boolean shouldRun() {
        return Store.shouldRun(settings);
    }

    /* ---------- settings and price changes ---------- */

    @Override
    public void onSharedPreferenceChanged(SharedPreferences p, String key) {
        if (Store.KEY_RECORD.equals(key)) {
            record = Store.record(this);
            render();
            updateNotification();
            return;
        }
        if (key != null && !Store.KEY_SETTINGS.equals(key)) return;
        JSONObject before = settings;
        settings = Store.settings(this);
        if (!shouldRun()) {
            stopSelf();
            return;
        }
        boolean sourceChanged = !before.optString("source").equals(settings.optString("source"));
        if (sourceChanged || before.optInt("interval") != settings.optInt("interval")) schedule();
        if (sourceChanged) {
            refresh("now");
        } else if (!before.optString("coin").equals(settings.optString("coin"))
            || !before.optString("currency").equals(settings.optString("currency"))
            || before.optBoolean("showBoth") != settings.optBoolean("showBoth")
            || !String.valueOf(before.opt("alerts")).equals(String.valueOf(settings.opt("alerts")))) {
            /*
             * e.g. Monero while using mempool.space, "show both" just turned on, or a new alert:
             * fetch right away if a price is missing or old. Otherwise a new alert may already be met.
             */
            if (Store.missingPrices(record, settings)) {
                refresh("now");
            } else if (Store.hasActiveAlerts(settings)) {
                final Context app = getApplicationContext();
                final JSONObject rec = record;
                try {
                    net.execute(new Runnable() { public void run() { Alerts.check(app, rec); } });
                } catch (RuntimeException e) { /* shutting down */ }
            }
        }
        startAppWatch();
        render();
        updateNotification();
    }

    /* ---------- refreshing ---------- */

    private void refresh(final String mode) {
        final Context app = getApplicationContext();
        try {
            net.execute(new Runnable() {
                public void run() { Fetcher.refresh(app, mode); }
            });
        } catch (RuntimeException e) {
            /* service is shutting down */
        }
    }

    private final Runnable tick = new Runnable() {
        public void run() {
            refresh("auto");
            main.postDelayed(this, Store.effectiveInterval(settings) * 1000L);
        }
    };

    private void schedule() {
        main.removeCallbacks(tick);
        if (screenOn) main.postDelayed(tick, Store.effectiveInterval(settings) * 1000L);
    }

    private final BroadcastReceiver screenReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            screenOn = Intent.ACTION_SCREEN_ON.equals(i.getAction());
            if (screenOn) {
                refresh("auto");   /* skipped if the saved price is still fresh */
                schedule();
                startAppWatch();
            } else {
                main.removeCallbacks(tick);
                main.removeCallbacks(appWatch);
            }
        }
    };

    /* ---------- which app is in front (per-app settings) ---------- */

    private boolean needsAppWatch() {
        return screenOn && settings.optBoolean("enabled") && Store.hasAppSettings(settings) && Store.usageAccess(this);
    }

    private final Runnable appWatch = new Runnable() {
        public void run() {
            String app = foregroundApp();
            if (app != null && !app.equals(currentApp)) {
                currentApp = app;
                render();
            }
            if (needsAppWatch()) main.postDelayed(this, APP_CHECK_MS);
        }
    };

    private void startAppWatch() {
        main.removeCallbacks(appWatch);
        if (needsAppWatch()) main.post(appWatch);
    }

    /*
     * The last app that came to the front since the previous check, or null if none did.
     * This app's own settings screen is ignored, so its "this app" stays the app you came from.
     */
    @SuppressWarnings("deprecation")
    private String foregroundApp() {
        if (!Store.usageAccess(this)) return null;
        UsageStatsManager um = getSystemService(UsageStatsManager.class);
        long now = System.currentTimeMillis();
        long from = lastAppCheck == 0 ? now - 10 * 60 * 1000L : lastAppCheck - 2000;
        lastAppCheck = now;
        UsageEvents events = um.queryEvents(from, now);
        if (events == null) return null;
        UsageEvents.Event e = new UsageEvents.Event();
        String found = null;
        while (events.hasNextEvent()) {
            events.getNextEvent(e);
            /* MOVE_TO_FOREGROUND has the same value as ACTIVITY_RESUMED (Android 10+) */
            if (e.getEventType() == UsageEvents.Event.MOVE_TO_FOREGROUND && !getPackageName().equals(e.getPackageName())) {
                found = e.getPackageName();
            }
        }
        return found;
    }

    private boolean hiddenHere() {
        return currentApp != null && Store.contains(settings.optJSONArray("hiddenApps"), currentApp);
    }

    /* Position for the app in front: its own if the user chose that, otherwise the shared one. */
    private JSONObject currentPos() {
        JSONObject own = currentApp == null ? null : settings.optJSONObject("appPositions").optJSONObject(currentApp);
        return own != null ? own : settings.optJSONObject("pos");
    }

    /* ---------- the box ---------- */

    private void render() {
        boolean show = settings.optBoolean("enabled") && Settings.canDrawOverlays(this) && !hiddenHere();
        if (!show) {
            removeBox();
            return;
        }
        if (box == null) build();

        /* Size and background come from the selected coin (and app); with two coins each line keeps its own colour and font. */
        String coin = settings.optString("coin");
        JSONObject look = Store.effectiveStyle(settings, coin, currentApp);
        float size = (float) look.optDouble("fontSize", 16);
        Typeface face = typeface(look.optString("fontFamily"), look.optInt("fontWeight", 600));
        int text = parseColor(look.optString("textColor"), Color.WHITE);
        int alpha = Math.round((float) look.optDouble("opacity", 0.9) * 255);
        int bg = (parseColor(look.optString("bgColor"), 0xff16181d) & 0x00ffffff) | (alpha << 24);
        style(detailView, size * 0.6f, face, text, 0.75f);
        detailView.setSingleLine(false);

        List<String> coins = Store.shownCoins(settings);
        boolean both = coins.size() > 1;
        boolean showSym = settings.optBoolean("showSymbol") || both;   /* labels tell the two lines apart */
        String cur = settings.optString("currency");
        int gap = Math.round(sp(size * 0.4f));
        ensureRows(coins.size());
        StringBuilder detail = new StringBuilder();
        for (int i = 0; i < coins.size(); i++) {
            String c = coins.get(i);
            int ci = Store.indexOf(Store.COINS, c);
            JSONObject own = both ? Store.effectiveStyle(settings, c, currentApp) : look;
            Typeface rowFace = typeface(own.optString("fontFamily"), own.optInt("fontWeight", 600));
            int rowText = parseColor(own.optString("textColor"), Color.WHITE);
            Row r = rows.get(i);
            style(r.sym, size * 0.62f, rowFace, rowText, 0.7f);
            style(r.price, size, rowFace, rowText, 1f);
            style(r.change, size * 0.7f, typeface(own.optString("fontFamily"), 600), rowText, 1f);
            ((LinearLayout.LayoutParams) r.price.getLayoutParams()).setMarginStart(showSym ? gap : 0);
            ((LinearLayout.LayoutParams) r.change.getLayoutParams()).setMarginStart(gap);

            Store.Quote q = Store.quote(record, settings, c, cur);
            boolean stale = Store.isStale(q, settings);
            r.sym.setText(Store.COIN_SYMBOLS[ci]);
            r.sym.setVisibility(showSym ? View.VISIBLE : View.GONE);
            r.price.setText(q != null ? Store.formatPrice(q.price, cur, settings.optBoolean("compact")) : "…");
            r.price.setAlpha(q != null && stale ? 0.5f : 1f);
            boolean hasChange = settings.optBoolean("showChange") && q != null && !Double.isNaN(q.change);
            r.change.setVisibility(hasChange ? View.VISIBLE : View.GONE);
            if (hasChange) {
                r.change.setText(Store.formatChange(q.change));
                r.change.setTextColor(q.change >= 0 ? 0xff22c55e : 0xffef4444);
            }
            if (detail.length() > 0) detail.append('\n');
            detail.append(q != null
                ? Store.COIN_LABELS[ci] + " · " + q.source + " · " + Store.timeAgo(q.updated) + (stale ? " · may be out of date" : "")
                : (record.isNull("error") ? "Loading price…" : Store.COIN_LABELS[ci] + ": could not load price"));
        }

        /* A bell after the first price while an alert has gone off; the details list which ones. */
        List<JSONObject> fired = Store.unseenAlerts(settings);
        if (bellView.getParent() != null) ((LinearLayout) bellView.getParent()).removeView(bellView);
        if (!fired.isEmpty()) {
            style(bellView, size * 0.7f, face, text, 1f);
            rows.get(0).line.addView(bellView, marginStart(gap / 2));
            for (JSONObject a : fired) {
                detail.append("\n🔔 ").append(Store.formatAlert(a)).append(" — reached ")
                    .append(Store.formatPrice(a.optDouble("triggeredPrice"), a.optString("currency"), false))
                    .append(", ").append(Store.timeAgo(a.optLong("triggeredAt")));
            }
        }
        detailView.setText(detail);

        GradientDrawable shape = new GradientDrawable();
        shape.setColor(bg);
        shape.setCornerRadius(sp(size * 0.55f));
        box.setBackground(shape);
        box.setPadding(Math.round(sp(size * 0.6f)), Math.round(sp(size * 0.3f)),
            Math.round(sp(size * 0.6f)), Math.round(sp(size * 0.3f)));

        if (!added) {
            try {
                wm.addView(box, lp);
                added = true;
            } catch (RuntimeException e) {
                return;   /* permission was just taken away */
            }
        }
        place();
    }

    private void build() {
        box = new LinearLayout(ui);
        box.setOrientation(LinearLayout.VERTICAL);
        rowsView = new LinearLayout(ui);
        rowsView.setOrientation(LinearLayout.VERTICAL);
        detailView = new TextView(ui);
        detailView.setVisibility(View.GONE);
        bellView = new TextView(ui);
        bellView.setText("🔔");
        bellView.setIncludeFontPadding(false);
        bellView.setContentDescription("A price alert went off");
        box.addView(rowsView);
        box.addView(detailView);
        box.setOnTouchListener(touch);
        /* A tap (also from screen readers) shows the details line; holding opens the settings. */
        box.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { toggleDetail(); }
        });
        box.setOnLongClickListener(new View.OnLongClickListener() {
            public boolean onLongClick(View v) { openSettings(); return true; }
        });

        lp = new WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        if (Build.VERSION.SDK_INT >= 28) {
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        }
    }

    /* One line per coin shown (one normally, two with "show both"). */
    private void ensureRows(int n) {
        while (rows.size() < n) {
            Row r = new Row();
            r.line = new LinearLayout(ui);
            r.line.setOrientation(LinearLayout.HORIZONTAL);
            r.line.setBaselineAligned(true);
            r.sym = new TextView(ui);
            r.price = new TextView(ui);
            r.change = new TextView(ui);
            for (TextView t : new TextView[]{r.sym, r.price, r.change}) {
                t.setSingleLine(true);
                t.setIncludeFontPadding(false);
                r.line.addView(t, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
            }
            r.sym.setLetterSpacing(0.04f);
            rowsView.addView(r.line);
            rows.add(r);
        }
        while (rows.size() > n) rowsView.removeView(rows.remove(rows.size() - 1).line);
    }

    private static LinearLayout.LayoutParams marginStart(int px) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        p.setMarginStart(px);
        return p;
    }

    private void removeBox() {
        if (!added) return;
        try { wm.removeViewImmediate(box); } catch (RuntimeException e) { /* already gone */ }
        added = false;
    }

    private void style(TextView t, float size, Typeface face, int color, float alpha) {
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, size);
        t.setTypeface(face);
        t.setTextColor(color);
        t.setAlpha(alpha);
    }

    private static Typeface typeface(String font, int weight) {
        int i = Math.max(0, Store.indexOf(Store.FONTS, font));
        Typeface base = Typeface.create(Store.FONT_FAMILIES[i], Typeface.NORMAL);
        if (Build.VERSION.SDK_INT >= 28) return Typeface.create(base, weight, false);
        return Typeface.create(base, weight >= 600 ? Typeface.BOLD : Typeface.NORMAL);
    }

    private static int parseColor(String hex, int fallback) {
        try { return Color.parseColor(hex); } catch (RuntimeException e) { return fallback; }
    }

    private float sp(float v) {
        return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, getResources().getDisplayMetrics());
    }

    /* Position is stored as a fraction of the free space, so it survives rotation and size changes. */
    private void place() {
        if (!added) return;
        box.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED);
        Rect free = freeSpace(box.getMeasuredWidth(), box.getMeasuredHeight());
        JSONObject pos = currentPos();
        lp.x = free.left + (int) Math.round(pos.optDouble("x", 0.98) * free.width());
        lp.y = free.top + (int) Math.round(pos.optDouble("y", 0.03) * free.height());
        try { wm.updateViewLayout(box, lp); } catch (RuntimeException e) { /* window gone */ }
    }

    /*
     * Where the box's top-left corner may go: the screen minus the status bar, navigation bar and
     * camera cutout (overlays are drawn below the status bar, so the box would hide behind it),
     * minus the box's own size.
     */
    @SuppressWarnings("deprecation")
    private Rect freeSpace(int w, int h) {
        Rect b;
        int left = 0, top = 0, right = 0, bottom = 0;
        if (Build.VERSION.SDK_INT >= 30) {
            android.view.WindowMetrics m = wm.getCurrentWindowMetrics();
            b = m.getBounds();
            android.graphics.Insets in = m.getWindowInsets().getInsetsIgnoringVisibility(
                android.view.WindowInsets.Type.systemBars() | android.view.WindowInsets.Type.displayCutout());
            left = in.left; top = in.top; right = in.right; bottom = in.bottom;
        } else {
            Point p = new Point();
            wm.getDefaultDisplay().getRealSize(p);
            b = new Rect(0, 0, p.x, p.y);
            top = systemDimen("status_bar_height");
            bottom = systemDimen("navigation_bar_height");
        }
        int maxX = Math.max(left, b.width() - right - w);
        int maxY = Math.max(top, b.height() - bottom - h);
        return new Rect(left, top, maxX, maxY);
    }

    private int systemDimen(String name) {
        int id = getResources().getIdentifier(name, "dimen", "android");
        return id > 0 ? getResources().getDimensionPixelSize(id) : 0;
    }

    /* Tap: show details for a few seconds. Hold: open settings. Drag: move. */
    private final View.OnTouchListener touch = new View.OnTouchListener() {
        private float downX, downY;
        private int startX, startY;
        private boolean moved, held;
        private final Runnable hold = new Runnable() {
            public void run() {
                held = true;
                openSettings();
            }
        };

        @Override
        public boolean onTouch(View v, MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = e.getRawX();
                    downY = e.getRawY();
                    startX = lp.x;
                    startY = lp.y;
                    moved = false;
                    held = false;
                    main.postDelayed(hold, ViewConfiguration.getLongPressTimeout());
                    return true;
                case MotionEvent.ACTION_MOVE: {
                    if (held) return true;
                    float dx = e.getRawX() - downX, dy = e.getRawY() - downY;
                    if (!moved && Math.abs(dx) + Math.abs(dy) < ViewConfiguration.get(ui).getScaledTouchSlop()) return true;
                    moved = true;
                    main.removeCallbacks(hold);
                    Rect free = freeSpace(box.getWidth(), box.getHeight());
                    lp.x = Math.min(Math.max(free.left, Math.round(startX + dx)), free.right);
                    lp.y = Math.min(Math.max(free.top, Math.round(startY + dy)), free.bottom);
                    try { wm.updateViewLayout(box, lp); } catch (RuntimeException ex) { /* window gone */ }
                    return true;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    main.removeCallbacks(hold);
                    if (held) return true;
                    if (moved) savePosition();
                    else if (e.getActionMasked() == MotionEvent.ACTION_UP) v.performClick();
                    return true;
                default:
                    return false;
            }
        }
    };

    private final Runnable hideDetail = new Runnable() {
        public void run() {
            detailView.setVisibility(View.GONE);
            place();
        }
    };

    private void toggleDetail() {
        boolean on = detailView.getVisibility() != View.VISIBLE;
        detailView.setVisibility(on ? View.VISIBLE : View.GONE);
        main.removeCallbacks(hideDetail);
        if (on) main.postDelayed(hideDetail, DETAIL_MS);
        place();
    }

    /* Saves to the front app's own position if it has one, otherwise to the shared position. */
    private void savePosition() {
        Rect free = freeSpace(box.getWidth(), box.getHeight());
        JSONObject s = Store.settings(this);
        try {
            JSONObject pos = new JSONObject()
                .put("x", Math.min(1, Math.max(0, (lp.x - free.left) / (double) Math.max(1, free.width()))))
                .put("y", Math.min(1, Math.max(0, (lp.y - free.top) / (double) Math.max(1, free.height()))));
            JSONObject own = s.getJSONObject("appPositions");
            if (currentApp != null && own.has(currentApp)) own.put(currentApp, pos);
            else s.put("pos", pos);
        } catch (JSONException e) {
            return;
        }
        Store.save(this, s);
    }

    private void openSettings() {
        Intent i = new Intent(this, MainActivity.class)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra(MainActivity.EXTRA_APP, currentApp != null ? currentApp : foregroundApp());
        try {
            startActivity(i);
        } catch (RuntimeException e) {
            /* blocked by the system; the app can still be opened from the launcher */
        }
    }

    /* ---------- notification ---------- */

    private Notification buildNotification() {
        Notification.Builder b = new Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setContentIntent(PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT));

        boolean enabled = settings.optBoolean("enabled");
        Store.Quote q = Store.quote(record, settings);
        if (settings.optBoolean("badge") && q != null) {
            String coin = Store.COIN_SYMBOLS[Store.indexOf(Store.COINS, settings.optString("coin"))];
            String change = Double.isNaN(q.change) ? "" : "   " + Store.formatChange(q.change);
            b.setContentTitle(coin + " " + Store.formatPrice(q.price, settings.optString("currency"), false) + change)
                .setContentText(q.source + (Store.isStale(q, settings) ? " · may be out of date" : ""))
                .setShowWhen(true)
                .setWhen(q.updated);
        } else if (enabled && !Settings.canDrawOverlays(this)) {
            b.setContentTitle("Coin Ticker needs a permission")
                .setContentText("Tap, then allow \"Display over other apps\".")
                .setShowWhen(false);
        } else {
            int waiting = 0;
            for (int i = 0; i < settings.optJSONArray("alerts").length(); i++) {
                if (settings.optJSONArray("alerts").optJSONObject(i).optBoolean("active")) waiting++;
            }
            String alerts = waiting == 0 ? "" : " Watching " + waiting + (waiting == 1 ? " price alert." : " price alerts.");
            b.setContentTitle("Coin Ticker")
                .setContentText((enabled ? "Price box is on." : "Price box is hidden.") + alerts)
                .setShowWhen(false);
        }

        /* "Turn off" when hiding the box also stops the service; "Hide box" when it keeps running. */
        boolean keepsRunning = settings.optBoolean("badge") || Store.hasActiveAlerts(settings);
        String toggle = enabled ? (keepsRunning ? "Hide box" : "Turn off") : "Show box";
        b.addAction(new Notification.Action.Builder((Icon) null, toggle, servicePending(ACTION_TOGGLE, 1)).build());
        b.addAction(new Notification.Action.Builder((Icon) null, "Refresh", servicePending(ACTION_REFRESH, 2)).build());
        return b.build();
    }

    private PendingIntent servicePending(String action, int code) {
        Intent i = new Intent(this, OverlayService.class).setAction(action);
        return PendingIntent.getForegroundService(this, code, i, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private void updateNotification() {
        if (!shouldRun()) return;
        getSystemService(NotificationManager.class).notify(NOTE_ID, buildNotification());
    }

    private static void put(JSONObject o, String k, Object v) {
        try { o.put(k, v); } catch (JSONException e) { throw new IllegalStateException(e); }
    }
}

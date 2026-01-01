package com.cointicker.overlay;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/*
 * Price alerts: the Android copy of checkAlerts() and notify() in extension/background.js.
 *
 * Each active alert fires once, when the price reaches its target (direction "above":
 * price >= target; "below": price <= target). Old prices are ignored, so a price saved
 * hours ago can't set off an alert. Called on the network thread after each price update.
 */
final class Alerts {
    private Alerts() {}

    static final String CHANNEL = "alerts";

    static synchronized void check(Context c, JSONObject record) {
        JSONObject s = Store.settings(c);   /* read again: the settings screen may have changed alerts */
        JSONArray alerts = s.optJSONArray("alerts");
        List<JSONObject> fired = new ArrayList<>();
        try {
            for (int i = 0; i < alerts.length(); i++) {
                JSONObject a = alerts.getJSONObject(i);
                if (!a.optBoolean("active")) continue;
                Store.Quote q = Store.quote(record, s, a.optString("coin"), a.optString("currency"));
                if (q == null || Store.isStale(q, s)) continue;
                boolean hit = "above".equals(a.optString("direction")) ? q.price >= a.optDouble("price") : q.price <= a.optDouble("price");
                if (!hit) continue;
                a.put("active", false)
                    .put("triggeredAt", System.currentTimeMillis())
                    .put("triggeredPrice", q.price)
                    .put("seen", false);
                fired.add(a);
            }
        } catch (JSONException e) {
            return;
        }
        if (fired.isEmpty()) return;
        Store.save(c, s);
        for (JSONObject a : fired) notify(c, a);
    }

    /* A notification that makes a sound, unless notifications aren't allowed (then only the bell shows). */
    private static void notify(Context c, JSONObject a) {
        if (Build.VERSION.SDK_INT >= 33
            && c.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return;
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        NotificationChannel ch = new NotificationChannel(CHANNEL, "Price alerts", NotificationManager.IMPORTANCE_HIGH);
        ch.setDescription("When a coin reaches a price you chose.");
        nm.createNotificationChannel(ch);

        int coin = Math.max(0, Store.indexOf(Store.COINS, a.optString("coin")));
        String cur = a.optString("currency");
        PendingIntent open = PendingIntent.getActivity(c, 3, new Intent(c, MainActivity.class),
            PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification n = new Notification.Builder(c, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(Store.COIN_SYMBOLS[coin] + " is " + a.optString("direction") + " "
                + Store.formatPrice(a.optDouble("price"), cur, false))
            .setContentText(Store.COIN_LABELS[coin] + " is now " + Store.formatPrice(a.optDouble("triggeredPrice"), cur, false) + ".")
            .setCategory(Notification.CATEGORY_REMINDER)
            .setAutoCancel(true)
            .setContentIntent(open)
            .build();
        try {
            nm.notify(1000 + (a.optString("id").hashCode() & 0xffff), n);
        } catch (RuntimeException e) {
            /* notifications blocked; the bell on the box still shows the alert */
        }
    }
}

package com.cointicker.overlay;

import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

import org.json.JSONException;
import org.json.JSONObject;

/*
 * Quick Settings tile: shows or hides the price box with one tap from the notification shade.
 * This is the phone version of the extension's keyboard shortcut (Alt+Shift+K).
 */
public class ToggleTile extends TileService {

    /* Asks the system to redraw the tile after the setting changed somewhere else. */
    static void update(Context c) {
        try {
            TileService.requestListeningState(c, new ComponentName(c, ToggleTile.class));
        } catch (RuntimeException e) {
            /* tile not added, or not allowed right now */
        }
    }

    @Override
    public void onStartListening() {
        show(Store.settings(this).optBoolean("enabled"));
    }

    @Override
    public void onClick() {
        JSONObject s = Store.settings(this);
        boolean on = !s.optBoolean("enabled");
        try {
            s.put("enabled", on);
        } catch (JSONException e) {
            return;
        }
        Store.save(this, s);
        show(on);
        /*
         * If the service isn't running yet, Android may refuse to start it from here.
         * Then open the app, which starts it (and asks for any missing permission).
         */
        if (!OverlayService.sync(this)) openApp();
    }

    private void show(boolean on) {
        Tile t = getQsTile();
        if (t == null) return;
        t.setState(on ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
        t.setLabel("Coin Ticker");
        if (Build.VERSION.SDK_INT >= 29) t.setSubtitle(on ? "Box shown" : "Box hidden");
        t.setContentDescription(on ? "Coin Ticker price box shown" : "Coin Ticker price box hidden");
        t.updateTile();
    }

    /* The Intent form is only used below Android 14, where the PendingIntent form doesn't exist. */
    @SuppressWarnings("deprecation")
    @android.annotation.SuppressLint("StartActivityAndCollapseDeprecated")
    private void openApp() {
        Intent i = new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                startActivityAndCollapse(PendingIntent.getActivity(this, 4, i,
                    PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT));
            } else {
                startActivityAndCollapse(i);
            }
        } catch (RuntimeException e) {
            /* the user can open the app from the launcher */
        }
    }
}

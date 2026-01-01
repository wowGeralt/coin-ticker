package com.cointicker.overlay;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/* Starts the price box again after the phone restarts or the app is updated, if it was on. */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context c, Intent intent) {
        String a = intent.getAction();
        if (Intent.ACTION_BOOT_COMPLETED.equals(a) || Intent.ACTION_MY_PACKAGE_REPLACED.equals(a)) {
            OverlayService.sync(c);
        }
    }
}

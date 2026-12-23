package com.andcli;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;

/** Exported token-checked broadcast: lets rootless Termux CLI ask the App to start the daemon via its Shizuku permission. */
public class DaemonStartReceiver extends BroadcastReceiver {
    public static final String ACTION = "com.andcli.action.START_DAEMON";

    @Override public void onReceive(final Context context, Intent intent) {
        if (intent == null || !ACTION.equals(intent.getAction())) return;
        final Context app = context.getApplicationContext();
        String expect = MainActivity.readSmallFile("/data/local/tmp/andcli/token");
        String got = intent.getStringExtra("token");
        if (expect.isEmpty() || got == null || !expect.equals(got)) return;
        SharedPreferences p = app.getSharedPreferences(MainActivity.PREFS, Context.MODE_PRIVATE);
        String mode = p.getString("control_mode", "");
        String cf = MainActivity.readSmallFile("/data/local/tmp/andcli/control");
        if (!"shizuku".equals(mode) && !"shizuku".equals(cf)) return;
        final PendingResult pr = goAsync();
        new Thread(new Runnable() { @Override public void run() {
            try {
                boolean ready = false;
                for (int i = 0; i < 35; i++) {
                    if (ShizukuControl.serviceAlive() && ShizukuControl.appGranted()) { ready = true; break; }
                    try { Thread.sleep(100); } catch (Throwable ignored) {}
                }
                if (ready) ShizukuControl.startDaemon(app, ShizukuControl.randomToken());
            } catch (Throwable ignored) {
            } finally {
                try { pr.finish(); } catch (Throwable ignored) {}
            }
        }}, "andcli-start-receiver").start();
    }
}

package com.andcli;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.RemoteInput;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.os.Handler;
import android.os.Looper;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

/** Notification-based pairing coordination (RemoteInput in notification shade, so the system pairing dialog stays open). */
public class PairingManager {
    public static final String PREFS = MainActivity.PREFS;
    public static final String CHANNEL = "pairing_alert";
    public static final int NOTIF_ID = 4401;
    public static final String ACTION_CODE = "com.andcli.action.PAIRING_CODE";
    public static final String KEY_CODE = "pairing_code";
    public static final String PAIR_TYPE = "_adb-tls-pairing._tcp";
    public static final String CONNECT_TYPE = "_adb-tls-connect._tcp";

    static final Handler main = new Handler(Looper.getMainLooper());
    static volatile Context APP = null;
    static NsdManager nsd;
    static final List<NsdManager.DiscoveryListener> listeners = new ArrayList<>();
    static final ArrayDeque<Object[]> queue = new ArrayDeque<>();
    static boolean resolving = false;
    static String resolvingType = "";

    public static SharedPreferences prefs(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static void ensureChannel(Context c) {
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        if (nm.getNotificationChannel(CHANNEL) == null) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, "配对码输入", NotificationManager.IMPORTANCE_HIGH);
            ch.setShowBadge(false);
            ch.enableVibration(true);
            nm.createNotificationChannel(ch);
        }
    }

    public static Notification buildNotification(Context c, String title, String text, boolean withInput, boolean ongoing, boolean autoCancel) {
        ensureChannel(c);
        Intent i = new Intent(c, PairingReceiver.class);
        i.setAction(ACTION_CODE);
        PendingIntent pi = PendingIntent.getBroadcast(c, 2, i, PendingIntent.FLAG_MUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification.Builder b = new Notification.Builder(c, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(new Notification.BigTextStyle().bigText(text))
            .setCategory(Notification.CATEGORY_STATUS)
            .setOngoing(ongoing)
            .setAutoCancel(autoCancel)
            .setOnlyAlertOnce(false);
        if (withInput) {
            RemoteInput ri = new RemoteInput.Builder(KEY_CODE)
                .setLabel("输入配对码")
                .setAllowFreeFormInput(true)
                .build();
            Notification.Action action = new Notification.Action.Builder(null, "输入配对码", pi)
                .addRemoteInput(ri)
                .setAllowGeneratedReplies(false)
                .build();
            b.addAction(action);
        }
        return b.build();
    }

    public static void post(Context c, String title, String text, boolean withInput, boolean ongoing, boolean autoCancel) {
        try {
            NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.notify(NOTIF_ID, buildNotification(c, title, text, withInput, ongoing, autoCancel));
        } catch (Throwable ignored) {}
    }

    public static void cancel(Context c) {
        try {
            NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.cancel(NOTIF_ID);
        } catch (Throwable ignored) {}
    }

    public static void start(Context c) {
        Context app = c.getApplicationContext();
        APP = app;
        prefs(app).edit()
            .putBoolean("pairing_active", true)
            .putString("pair_port", "")
            .putString("connect_port", "")
            .commit();
        startDiscovery(app);
        post(app, "输入配对码",
            "在“无线调试”里点“使用配对码配对设备”，保持弹窗开着；下拉通知栏点「输入配对码」，填入系统显示的 6 位配对码。",
            true, true, false);
    }

    public static void stop(Context c) {
        Context app = c.getApplicationContext();
        prefs(app).edit().putBoolean("pairing_active", false).commit();
        try { app.stopService(new Intent(app, PairingService.class)); } catch (Throwable ignored) {}
        stopDiscovery();
        cancel(app);
    }

    public static void startDiscovery(Context c) {
        APP = c.getApplicationContext();
        if (nsd == null) {
            nsd = (NsdManager) c.getApplicationContext().getSystemService(Context.NSD_SERVICE);
        }
        if (nsd == null) return;
        if (!listeners.isEmpty()) return;
        main.post(new Runnable() { @Override public void run() {
            if (nsd == null || !listeners.isEmpty()) return;
            startOne(PAIR_TYPE, "pair");
            startOne(CONNECT_TYPE, "connect");
        }});
    }

    static void startOne(final String type, final String kind) {
        try {
            NsdManager.DiscoveryListener l = new NsdManager.DiscoveryListener() {
                @Override public void onDiscoveryStarted(String t) {}
                @Override public void onServiceFound(final NsdServiceInfo info) {
                    main.post(new Runnable() { @Override public void run() {
                        queue.add(new Object[]{info, kind});
                        pumpResolve();
                    }});
                }
                @Override public void onServiceLost(NsdServiceInfo info) {}
                @Override public void onDiscoveryStopped(String t) {}
                @Override public void onStartDiscoveryFailed(String t, int e) {}
                @Override public void onStopDiscoveryFailed(String t, int e) {}
            };
            listeners.add(l);
            nsd.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, l);
        } catch (Throwable ignored) {}
    }

    static void pumpResolve() {
        if (resolving || queue.isEmpty() || nsd == null) return;
        Object[] item = queue.poll();
        final NsdServiceInfo info = (NsdServiceInfo) item[0];
        resolvingType = String.valueOf(item[1]);
        resolving = true;
        try {
            nsd.resolveService(info, new NsdManager.ResolveListener() {
                @Override public void onResolveFailed(NsdServiceInfo i, int e) {
                    resolving = false;
                    pumpResolve();
                }
                @Override public void onServiceResolved(NsdServiceInfo i) {
                    final int port = i.getPort();
                    final String kind = resolvingType;
                    try {
                        Context cc = APP;
                        if (cc != null) {
                            if ("pair".equals(kind)) prefs(cc).edit().putString("pair_port", String.valueOf(port)).commit();
                            else prefs(cc).edit().putString("connect_port", String.valueOf(port)).commit();
                        }
                    } catch (Throwable ignored) {}
                    resolving = false;
                    main.post(new Runnable() { @Override public void run() { pumpResolve(); }});
                }
            });
        } catch (Throwable t) {
            resolving = false;
        }
    }

    static void stopDiscovery() {
        if (nsd != null) for (NsdManager.DiscoveryListener l : listeners) {
            try { nsd.stopServiceDiscovery(l); } catch (Throwable ignored) {}
        }
        listeners.clear();
        queue.clear();
        resolving = false;
    }
}

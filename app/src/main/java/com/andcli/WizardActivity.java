package com.andcli;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

/** In-app setup wizard. Pairing code is entered from the notification RemoteInput so the Settings pairing dialog stays open (code unchanged). */
public class WizardActivity extends Activity {
    LinearLayout root;
    TextView tvAdb, tvDev, tvWifi, tvPorts, tvState, tvLog;
    Handler handler = new Handler(Looper.getMainLooper());
    boolean pendingStart = false;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        build();
        tvAdb = tv("内置 adb: 检测中…", 12);
        root.addView(tvAdb, 0);
        new Thread(new Runnable() { @Override public void run() {
            final String v = AdbRunner.version(getApplicationContext());
            handler.post(new Runnable() { @Override public void run() { tvAdb.setText("内置 adb: " + v); }});
        }}).start();
        handler.post(refresh);
    }

    @Override protected void onResume() { super.onResume(); handler.removeCallbacks(refresh); handler.post(refresh); }
    @Override protected void onDestroy() { super.onDestroy(); handler.removeCallbacks(refresh); }

    void build() {
        ScrollView sv = new ScrollView(this);
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(18), dp(14), dp(18), dp(24));
        sv.addView(root);
        setContentView(sv);
        root.addView(tv("连接向导 · 无线调试（免 Root）", 20));
        root.addView(tv("全程在本 App 内完成：配对码从通知栏输入，不用离开系统配对弹窗。", 13));

        root.addView(tv("1. 开发者选项", 16));
        tvDev = tv("开发者选项: 检测中…", 14);
        root.addView(tvDev);
        root.addView(row(
            btn("打开关于手机", new View.OnClickListener() { @Override public void onClick(View v) {
                open(new Intent(Settings.ACTION_DEVICE_INFO_SETTINGS));
            }}),
            btn("打开开发者选项", new View.OnClickListener() { @Override public void onClick(View v) {
                open(new Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS));
            }})
        ));
        root.addView(tv("未开启开发者选项时：先点“打开关于手机”，连续点“版本号”7 次，按系统提示输入锁屏密码。", 12));

        root.addView(tv("2. 无线调试（需已连接 WLAN）", 16));
        tvWifi = tv("无线调试: 检测中…", 14);
        root.addView(tvWifi);
        root.addView(row(
            btn("打开无线调试", new View.OnClickListener() { @Override public void onClick(View v) { openWireless(); }}),
            btn("打开 WLAN", new View.OnClickListener() { @Override public void onClick(View v) {
                open(new Intent(Settings.ACTION_WIFI_SETTINGS));
            }})
        ));

        root.addView(tv("3. 用配对码配对（通知栏输入）", 16));
        root.addView(tv("① 点下面「开始配对并打开无线调试」。\n② 进入“无线调试”后点“使用配对码配对设备”，保持弹窗开着。\n③ 下拉通知栏，点「输入配对码」填入系统显示的 6 位码。\n配对码只在通知栏输入，不要返回 App，否则配对弹窗会关闭、配对码会变。", 13));
        root.addView(row(
            btn("开始配对并打开无线调试", new View.OnClickListener() { @Override public void onClick(View v) {
                if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                    pendingStart = true;
                    requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 77);
                } else {
                    startPairAndOpen();
                }
            }}),
            btn("停止配对", new View.OnClickListener() { @Override public void onClick(View v) {
                PairingManager.stop(WizardActivity.this);
                log("已停止配对并清除通知");
            }})
        ));
        tvPorts = tv("自动发现端口: 等待配对窗口…", 13);
        root.addView(tvPorts);
        tvState = tv("配对状态: 未开始", 13);
        root.addView(tvState);

        tvLog = tv("", 12);
        root.addView(tvLog);
        root.addView(row(
            btn("返回", new View.OnClickListener() { @Override public void onClick(View v) { finish(); }}),
            btn("打开无线调试页", new View.OnClickListener() { @Override public void onClick(View v) { openWireless(); }})
        ));
    }

    @Override public void onRequestPermissionsResult(int req, String[] perms, int[] grants) {
        super.onRequestPermissionsResult(req, perms, grants);
        if (req == 77 && pendingStart) {
            pendingStart = false;
            if (grants != null && grants.length > 0 && grants[0] == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                startPairAndOpen();
            } else {
                log("通知权限被拒绝：没有通知就无法在通知栏输入配对码。请在系统设置里给 andcli 打开通知权限。");
                toast("需要通知权限才能在通知栏输入配对码");
            }
        }
    }

    void startPairAndOpen() {
        PairingManager.start(this);
        log("已发出配对通知并开始自动发现端口；现在打开无线调试 → 使用配对码配对设备，保持弹窗，下拉通知栏点「输入配对码」");
        openWireless();
    }

    final Runnable refresh = new Runnable() { @Override public void run() {
        try {
            boolean dev = Settings.Global.getInt(getContentResolver(), Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) == 1;
            tvDev.setText("开发者选项: " + (dev ? "已开启" : "未开启"));
            int adb = Settings.Global.getInt(getContentResolver(), "adb_wifi_enabled", 0);
            tvWifi.setText("无线调试: " + (adb == 1 ? "已开启" : "未开启（需连接 WLAN 后开启）"));
            SharedPreferences p = getSharedPreferences(MainActivity.PREFS, MODE_PRIVATE);
            String pp = p.getString("pair_port", "");
            String cp = p.getString("connect_port", "");
            tvPorts.setText("自动发现端口: 配对端口 " + (pp.isEmpty() ? "未发现" : pp) + " · 连接端口 " + (cp.isEmpty() ? "未发现" : cp));
            boolean active = p.getBoolean("pairing_active", false);
            String mode = p.getString("control_mode", "");
            String token = p.getString("daemon_token", "");
            tvState.setText("配对状态: " + (active ? "进行中（请用通知栏输入配对码）" : ("adb".equals(mode) && !token.isEmpty() ? "已完成 · 控制模式 adb" : "未开始")));
        } catch (Throwable ignored) {}
        handler.postDelayed(this, 800);
    }};

    void openWireless() {
        try {
            Intent i = new Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS);
            Bundle args = new Bundle();
            args.putString(":settings:fragment_args_key", "toggle_adb_wireless");
            i.putExtra(":settings:fragment_args_key", "toggle_adb_wireless");
            i.putExtra(":settings:show_fragment_args", args);
            startActivity(i);
        } catch (Throwable t) {
            open(new Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS));
        }
    }

    void open(Intent i) {
        try { startActivity(i); } catch (Throwable t) { log("无法打开: " + t); }
    }

    TextView tv(String s, int sp) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setPadding(0, dp(6), 0, dp(4));
        return t;
    }

    LinearLayout row(View... views) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setPadding(0, dp(4), 0, dp(4));
        for (View v : views) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            lp.setMargins(dp(2), 0, dp(2), 0);
            r.addView(v, lp);
        }
        return r;
    }

    Button btn(String s, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(s);
        b.setAllCaps(false);
        b.setOnClickListener(l);
        return b;
    }

    void log(String s) { tvLog.setText(s); }
    void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_SHORT).show(); }
    int dp(int v) { return (int) (v * getResources().getDisplayMetrics().density); }
}

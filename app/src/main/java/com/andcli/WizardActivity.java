package com.andcli;

import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;

import rikka.shizuku.Shizuku;

/** In-app setup wizard (Material 3, concise): Shizuku one-tap or wireless-debugging pairing. */
public class WizardActivity extends AppCompatActivity {
    LinearLayout root;
    TextView tvAdb, tvDev, tvWifi, tvPorts, tvState, tvLog, tvShizuku;
    Handler handler = new Handler(Looper.getMainLooper());
    boolean pendingStart = false;
    boolean pendingShizuku = false;

    final Shizuku.OnRequestPermissionResultListener shizukuPermListener = new Shizuku.OnRequestPermissionResultListener() {
        @Override public void onRequestPermissionResult(final int requestCode, final int grantResult) {
            if (requestCode != ShizukuControl.REQUEST_CODE) return;
            runOnUiThread(new Runnable() { @Override public void run() {
                if (grantResult == PackageManager.PERMISSION_GRANTED) {
                    startShizuku();
                } else {
                    toast("Shizuku 授权被拒绝");
                }
            }});
        }
    };

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        try { Shizuku.addRequestPermissionResultListener(shizukuPermListener); } catch (Throwable ignored) {}
        build();
        new Thread(new Runnable() { @Override public void run() {
            final String v = AdbRunner.version(getApplicationContext());
            handler.post(new Runnable() { @Override public void run() { tvAdb.setText("内置 adb · " + v); }});
        }}).start();
        handler.post(refresh);
    }

    @Override protected void onResume() { super.onResume(); handler.removeCallbacks(refresh); handler.post(refresh); }

    @Override protected void onDestroy() {
        super.onDestroy();
        handler.removeCallbacks(refresh);
        try { Shizuku.removeRequestPermissionResultListener(shizukuPermListener); } catch (Throwable ignored) {}
    }

    void build() {
        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        sv.setBackgroundColor(0xFFF7F8FC);
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(20), dp(16), dp(32));
        sv.addView(root);
        setContentView(sv);

        TextView title = tv("连接向导", 28);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(0xFF1A1C1E);
        root.addView(title);
        TextView sub = tv("免 Root · Shizuku 一键启动 / 无线调试配对", 13);
        sub.setTextColor(0xFF5F6368);
        sub.setPadding(0, dp(2), 0, dp(14));
        root.addView(sub);

        // Shizuku card
        LinearLayout sc = card("Shizuku");
        tvShizuku = tv("检测中…", 13);
        tvShizuku.setTextColor(0xFF1A1C1E);
        tvShizuku.setPadding(0, dp(4), 0, dp(8));
        sc.addView(tvShizuku);
        Button bShizuku = materialBtn("Shizuku 授权并启动 daemon", true);
        sc.addView(bShizuku, matchLp());
        bShizuku.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { onShizukuClick(); }
        });
        TextView shHint = tv("App 直接调用，无需 rish / 通知栏配对", 11);
        shHint.setTextColor(0xFF5F6368);
        shHint.setPadding(0, dp(6), 0, 0);
        sc.addView(shHint);

        // Wireless debugging card
        LinearLayout wc = card("无线调试");
        tvWifi = tv("无线调试：检测中…", 13);
        tvWifi.setTextColor(0xFF1A1C1E);
        tvWifi.setPadding(0, dp(2), 0, dp(8));
        wc.addView(tvWifi);
        LinearLayout wrow = new LinearLayout(this);
        wrow.setOrientation(LinearLayout.HORIZONTAL);
        Button bWireless = materialBtn("打开无线调试", true);
        Button bWlan = materialBtn("打开 WLAN", false);
        addWeighted(wrow, bWireless);
        addWeighted(wrow, bWlan);
        wc.addView(wrow);
        bWireless.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { openWireless(); }
        });
        bWlan.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { open(new Intent(Settings.ACTION_WIFI_SETTINGS)); }
        });

        TextView steps = tv("① 点「开始配对」\n② 系统里选「使用配对码配对设备」\n③ 下拉通知栏点「输入配对码」", 13);
        steps.setTextColor(0xFF1A1C1E);
        steps.setLineSpacing(dp(2), 1f);
        steps.setPadding(0, dp(12), 0, dp(8));
        wc.addView(steps);

        LinearLayout prow = new LinearLayout(this);
        prow.setOrientation(LinearLayout.HORIZONTAL);
        Button bStart = materialBtn("开始配对", true);
        Button bStop = materialBtn("停止", false);
        addWeighted(prow, bStart);
        addWeighted(prow, bStop);
        wc.addView(prow);
        bStart.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED) {
                    pendingStart = true;
                    requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 77);
                } else {
                    startPairAndOpen();
                }
            }
        });
        bStop.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                PairingManager.stop(WizardActivity.this);
                log("已停止配对并清除通知");
            }
        });
        tvPorts = tv("配对端口 — · 连接端口 —", 12);
        tvPorts.setTextColor(0xFF5F6368);
        tvPorts.setPadding(0, dp(8), 0, 0);
        wc.addView(tvPorts);
        tvState = tv("配对状态：未开始", 12);
        tvState.setTextColor(0xFF5F6368);
        tvState.setPadding(0, dp(2), 0, 0);
        wc.addView(tvState);
        tvLog = tv("", 11);
        tvLog.setTextColor(0xFF9AA0A6);
        tvLog.setPadding(0, dp(4), 0, 0);
        wc.addView(tvLog);

        // Developer options card
        LinearLayout dc = card("开发者选项");
        tvDev = tv("开发者选项：检测中…", 13);
        tvDev.setTextColor(0xFF1A1C1E);
        tvDev.setPadding(0, dp(2), 0, dp(8));
        dc.addView(tvDev);
        Button bDev = materialBtn("打开开发者选项", false);
        dc.addView(bDev, matchLp());
        bDev.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { open(new Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)); }
        });
        TextView devHint = tv("未开启：关于手机 → 连点版本号 7 次", 11);
        devHint.setTextColor(0xFF5F6368);
        devHint.setPadding(0, dp(6), 0, 0);
        dc.addView(devHint);

        Button back = materialBtn("返回设置", false);
        root.addView(back, matchLp());
        back.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { finish(); }
        });
        tvAdb = tv("内置 adb · 检测中…", 11);
        tvAdb.setTextColor(0xFF9AA0A6);
        tvAdb.setPadding(dp(4), dp(10), 0, 0);
        root.addView(tvAdb);
    }

    LinearLayout card(String title) {
        MaterialCardView c = new MaterialCardView(this);
        c.setCardBackgroundColor(Color.WHITE);
        c.setRadius(dp(20));
        c.setCardElevation(0);
        c.setStrokeColor(0xFFDDE3EC);
        c.setStrokeWidth(dp(1));
        c.setContentPadding(dp(16), dp(14), dp(16), dp(14));
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        TextView t = tv(title, 14);
        t.setTextColor(0xFF0B57D0);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setPadding(0, 0, 0, dp(4));
        content.addView(t);
        c.addView(content);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, 0, 0, dp(12));
        root.addView(c, lp);
        return content;
    }

    LinearLayout.LayoutParams matchLp() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, dp(2), 0, dp(2));
        return lp;
    }

    Button materialBtn(String text, boolean filled) {
        MaterialButton b = new MaterialButton(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        b.setCornerRadius(dp(22));
        b.setInsetTop(0);
        b.setInsetBottom(0);
        b.setMinHeight(dp(42));
        if (filled) {
            b.setBackgroundTintList(ColorStateList.valueOf(0xFF0B57D0));
            b.setTextColor(Color.WHITE);
        } else {
            b.setBackgroundTintList(ColorStateList.valueOf(Color.TRANSPARENT));
            b.setTextColor(0xFF0B57D0);
            b.setStrokeColor(ColorStateList.valueOf(0xFF0B57D0));
            b.setStrokeWidth(dp(1));
        }
        return b;
    }

    void addWeighted(LinearLayout row, View v) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        lp.setMargins(dp(4), 0, dp(4), 0);
        row.addView(v, lp);
    }

    @Override public void onRequestPermissionsResult(int req, String[] perms, int[] grants) {
        super.onRequestPermissionsResult(req, perms, grants);
        if (req == 77 && pendingStart) {
            pendingStart = false;
            if (grants != null && grants.length > 0 && grants[0] == PackageManager.PERMISSION_GRANTED) startPairAndOpen();
            else { log("需要通知权限才能在通知栏输入配对码"); toast("需要通知权限"); }
        }
    }

    void onShizukuClick() {
        if (!ShizukuControl.serviceAlive()) {
            toast("请先打开 Shizuku 启动服务");
            return;
        }
        if (!ShizukuControl.appGranted()) {
            toast("正在请求 Shizuku 授权…");
            try { ShizukuControl.requestPermission(); } catch (Throwable t) { toast("请求授权失败: " + t); }
            return;
        }
        startShizuku();
    }

    void startShizuku() {
        toast("正在通过 Shizuku 启动 daemon…");
        new Thread(new Runnable() { @Override public void run() {
            final boolean ok = ShizukuControl.startDaemon(WizardActivity.this, ShizukuControl.randomToken());
            runOnUiThread(new Runnable() { @Override public void run() {
                toast(ok ? "Shizuku 已启动 daemon" : "Shizuku 启动失败");
                handler.post(refresh);
            }});
        }}).start();
    }

    void startPairAndOpen() {
        PairingManager.start(this);
        log("已发出配对通知，按提示操作");
        openWireless();
    }

    final Runnable refresh = new Runnable() { @Override public void run() {
        try {
            boolean dev = Settings.Global.getInt(getContentResolver(), Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) == 1;
            tvDev.setText("开发者选项：" + (dev ? "已开启" : "未开启"));
            int adb = Settings.Global.getInt(getContentResolver(), "adb_wifi_enabled", 0);
            tvWifi.setText("无线调试：" + (adb == 1 ? "已开启" : "未开启（需 WLAN）"));
            SharedPreferences p = getSharedPreferences(MainActivity.PREFS, MODE_PRIVATE);
            String pp = p.getString("pair_port", "");
            String cp = p.getString("connect_port", "");
            tvPorts.setText("配对端口 " + (pp.isEmpty() ? "—" : pp) + " · 连接端口 " + (cp.isEmpty() ? "—" : cp));
            boolean active = p.getBoolean("pairing_active", false);
            String mode = p.getString("control_mode", "");
            String token = p.getString("daemon_token", "");
            tvState.setText("配对状态：" + (active ? "进行中，请在通知栏输入配对码"
                : ("adb".equals(mode) && !token.isEmpty() ? "已完成 · 无线调试" : ("shizuku".equals(mode) && !token.isEmpty() ? "已完成 · Shizuku" : "未开始"))));
            String sh;
            if (!ShizukuControl.serviceAlive()) sh = "服务未运行 · 先打开 Shizuku";
            else if (!ShizukuControl.appGranted()) sh = "服务运行中 · 本 App 未授权";
            else sh = "服务运行中 · 本 App 已授权";
            tvShizuku.setText(sh);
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
        t.setPadding(0, dp(4), 0, dp(2));
        return t;
    }

    void log(String s) { tvLog.setText(s); }
    void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_SHORT).show(); }
    int dp(int v) { return (int) (v * getResources().getDisplayMetrics().density); }
}

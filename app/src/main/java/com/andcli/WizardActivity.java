package com.andcli;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.InputType;
import android.util.TypedValue;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

/** In-app manual setup wizard: developer options, wireless debugging, pairing code, bundled adb pairing/connect. */
public class WizardActivity extends Activity {
    static final String PAIR_TYPE = "_adb-tls-pairing._tcp";
    static final String CONNECT_TYPE = "_adb-tls-connect._tcp";

    SharedPreferences prefs;
    Handler main = new Handler(Looper.getMainLooper());
    TextView tvDev, tvWifi, tvAdb, tvShizuku, tvLog;
    EditText etCode, etPairPort, etConnectPort;
    NsdManager nsd;
    final List<NsdManager.DiscoveryListener> listeners = new ArrayList<>();
    final ArrayDeque<Object[]> resolveQueue = new ArrayDeque<>();
    boolean resolving = false;
    String resolvingType = "";
    boolean busy = false;
    int counter = 0;

    int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    TextView tv(String s, float sp) {
        TextView v = new TextView(this);
        v.setText(s);
        v.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        v.setTextColor(0xFF111111);
        return v;
    }

    Button btn(String s, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(s);
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        b.setOnClickListener(l);
        return b;
    }

    LinearLayout row(Button a, Button b) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.addView(a, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        if (b != null) r.addView(b, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        return r;
    }

    EditText num(String hint, int maxLen) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setInputType(InputType.TYPE_CLASS_NUMBER);
        e.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        if (maxLen > 0) e.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(maxLen)});
        return e;
    }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        prefs = getSharedPreferences(MainActivity.PREFS, MODE_PRIVATE);
        build();
        new Thread(new Runnable() { @Override public void run() {
            final String ver = AdbRunner.version(WizardActivity.this);
            runOnUiThread(new Runnable() { @Override public void run() { tvAdb.setText("内置 adb: " + ver); } });
        }}).start();
    }

    @Override protected void onResume() { super.onResume(); refresh(); main.postDelayed(ticker, 1500); }
    @Override protected void onPause() { super.onPause(); main.removeCallbacks(ticker); stopDiscovery(); }
    final Runnable ticker = new Runnable() { @Override public void run() { refresh(); main.postDelayed(this, 1500); } };

    void build() {
        ScrollView sv = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(20), dp(22), dp(20), dp(32));
        root.addView(tv("连接向导 · 无线调试（免 Root）", 23));
        TextView intro = tv("按下面 3 步做即可，全程在本 App 里完成，不需要 Termux 或电脑。", 13);
        intro.setPadding(0, dp(6), 0, dp(12));
        root.addView(intro);
        tvAdb = tv("内置 adb: 检测中…", 12);
        tvAdb.setPadding(0, 0, 0, dp(8));
        root.addView(tvAdb);

        root.addView(tv("1. 开发者选项", 18));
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
        TextView devHint = tv("未开启开发者选项时：先点“打开关于手机”，连续点“版本号”7 次，按系统提示输入锁屏密码。", 12);
        devHint.setPadding(0, 0, 0, dp(12));
        root.addView(devHint);

        root.addView(tv("2. 无线调试", 18));
        tvWifi = tv("无线调试: 检测中…", 14);
        root.addView(tvWifi);
        root.addView(row(
            btn("打开无线调试", new View.OnClickListener() { @Override public void onClick(View v) {
                openWireless();
            }}),
            btn("打开 WLAN", new View.OnClickListener() { @Override public void onClick(View v) {
                open(new Intent(Settings.ACTION_WIFI_SETTINGS));
            }})
        ));
        TextView wifiHint = tv("手机需连接 WLAN。打开开发者选项里的“无线调试”开关；系统弹“允许无线调试?”时点允许。", 12);
        wifiHint.setPadding(0, 0, 0, dp(12));
        root.addView(wifiHint);

        root.addView(tv("3. 使用配对码配对", 18));
        TextView pairHint = tv("在“无线调试”页面点“使用配对码配对设备”，把弹窗里的 6 位配对码和端口填到下面；连接端口填无线调试主页“IP 地址和端口”里的端口。也可以点“自动查找端口”。", 12);
        pairHint.setPadding(0, dp(2), 0, dp(8));
        root.addView(pairHint);

        etCode = num("配对码（6位数字）", 6);
        root.addView(etCode);
        etPairPort = num("配对端口（配对弹窗里显示）", 5);
        root.addView(etPairPort);
        etConnectPort = num("连接端口（无线调试主页显示）", 5);
        root.addView(etConnectPort);

        root.addView(row(
            btn("自动查找端口", new View.OnClickListener() { @Override public void onClick(View v) { startDiscovery(); }}),
            btn("配对并连接", new View.OnClickListener() { @Override public void onClick(View v) { doPairAndConnect(); }})
        ));
        root.addView(row(
            btn("打开 Shizuku（若已安装）", new View.OnClickListener() { @Override public void onClick(View v) { openShizuku(); }}),
            btn("刷新检测", new View.OnClickListener() { @Override public void onClick(View v) { refresh(); }})
        ));

        tvShizuku = tv("Shizuku: 检测中…", 12);
        root.addView(tvShizuku);

        tvLog = tv("", 12);
        tvLog.setPadding(0, dp(12), 0, 0);
        root.addView(tvLog);

        TextView foot = tv("说明：配对成功后本 App 会用内置 adb 自动连接本机无线调试端口，并以 shell(uid 2000) 启动 daemon，控制方式自动设为“adb”。", 12);
        foot.setPadding(0, dp(14), 0, 0);
        root.addView(foot);

        sv.addView(root);
        setContentView(sv);
    }

    void open(Intent i) {
        try { startActivity(i); }
        catch (Throwable t) {
            try { startActivity(new Intent(Settings.ACTION_SETTINGS)); }
            catch (Throwable t2) { toast("无法打开系统设置: " + t2); }
        }
    }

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

    void openShizuku() {
        Intent i = getPackageManager().getLaunchIntentForPackage("moe.shizuku.privileged.api");
        if (i == null) { toast("未安装 Shizuku"); return; }
        try { startActivity(i); } catch (Throwable t) { toast("打不开 Shizuku: " + t); }
    }

    void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_SHORT).show(); }

    void log(final String s) {
        runOnUiThread(new Runnable() { @Override public void run() {
            if (tvLog != null) tvLog.append(s + "\n");
        }});
    }

    void refresh() {
        int dev = 0, wifi = 0;
        try { dev = Settings.Global.getInt(getContentResolver(), "development_settings_enabled", 0); } catch (Throwable ignored) {}
        try { wifi = Settings.Global.getInt(getContentResolver(), "adb_wifi_enabled", 0); } catch (Throwable ignored) {}
        tvDev.setText("开发者选项: " + (dev == 1 ? "已开启" : "未开启"));
        tvWifi.setText("无线调试: " + (wifi == 1 ? "已开启" : "未开启"));
        boolean shizuku = false;
        try { getPackageManager().getPackageInfo("moe.shizuku.privileged.api", 0); shizuku = true; } catch (Throwable ignored) {}
        tvShizuku.setText("Shizuku: " + (shizuku ? "App 已安装" : "未安装"));
    }

    // ---------- mDNS port discovery ----------
    void startDiscovery() {
        stopDiscovery();
        nsd = (NsdManager) getSystemService(NSD_SERVICE);
        if (nsd == null) { log("此设备不支持 NsdManager，请手动填写端口"); return; }
        log("正在查找端口… 请先在无线调试页打开“使用配对码配对设备”");
        startOne(PAIR_TYPE, "pair");
        startOne(CONNECT_TYPE, "connect");
        main.postDelayed(new Runnable() { @Override public void run() {
            stopDiscovery();
            log("mDNS 查找结束；没找到的端口请从系统页面手动填写。");
        }}, 15000);
    }

    void startOne(String type, final String kind) {
        try {
            NsdManager.DiscoveryListener l = new NsdManager.DiscoveryListener() {
                @Override public void onDiscoveryStarted(String t) {}
                @Override public void onServiceFound(final NsdServiceInfo info) {
                    main.post(new Runnable() { @Override public void run() {
                        resolveQueue.add(new Object[]{info, kind}); pumpResolve();
                    }});
                }
                @Override public void onServiceLost(NsdServiceInfo info) {}
                @Override public void onDiscoveryStopped(String t) {}
                @Override public void onStartDiscoveryFailed(String t, int e) { log("查找启动失败: " + t + " err=" + e); }
                @Override public void onStopDiscoveryFailed(String t, int e) {}
            };
            listeners.add(l);
            nsd.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, l);
        } catch (Throwable t) { log("discover 失败: " + t); }
    }

    void pumpResolve() {
        if (resolving || resolveQueue.isEmpty() || nsd == null) return;
        Object[] item = resolveQueue.poll();
        final NsdServiceInfo info = (NsdServiceInfo) item[0];
        resolvingType = String.valueOf(item[1]);
        resolving = true;
        try {
            nsd.resolveService(info, new NsdManager.ResolveListener() {
                @Override public void onResolveFailed(NsdServiceInfo i, int e) { resolving = false; pumpResolve(); }
                @Override public void onServiceResolved(NsdServiceInfo i) {
                    final int port = i.getPort();
                    final String kind = resolvingType;
                    runOnUiThread(new Runnable() { @Override public void run() {
                        if ("pair".equals(kind) && etPairPort.getText().length() == 0) etPairPort.setText(String.valueOf(port));
                        else if ("connect".equals(kind) && etConnectPort.getText().length() == 0) etConnectPort.setText(String.valueOf(port));
                        log("找到 " + ("pair".equals(kind) ? "配对端口" : "连接端口") + ": " + port);
                    }});
                    resolving = false;
                    main.post(new Runnable() { @Override public void run() { pumpResolve(); }});
                }
            });
        } catch (Throwable t) { resolving = false; log("resolve 失败: " + t); }
    }

    void stopDiscovery() {
        if (nsd != null) for (NsdManager.DiscoveryListener l : listeners) {
            try { nsd.stopServiceDiscovery(l); } catch (Throwable ignored) {}
        }
        listeners.clear();
        resolveQueue.clear();
        resolving = false;
    }

    // ---------- pair + connect + start daemon ----------
    void doPairAndConnect() {
        if (busy) return;
        String code = etCode.getText().toString().trim();
        String ps = etPairPort.getText().toString().trim();
        String cs = etConnectPort.getText().toString().trim();
        if (!code.matches("\\d{6}")) { toast("配对码必须是 6 位数字"); return; }
        int pairPort, connectPort;
        try { pairPort = Integer.parseInt(ps); connectPort = Integer.parseInt(cs); } catch (Throwable t) { toast("请填写配对端口和连接端口"); return; }
        if (pairPort <= 0 || pairPort > 65535 || connectPort <= 0 || connectPort > 65535) { toast("端口范围不正确"); return; }
        busy = true;
        log("开始配对…");
        final String fcode = code;
        final int fp = pairPort, fc = connectPort;
        new Thread(new Runnable() { @Override public void run() {
            try {
                AdbRunner.Result pr = AdbRunner.runTimeout(WizardActivity.this, 25000, "pair", "127.0.0.1:" + fp, fcode);
                log("adb pair:\n" + pr.output.trim());
                String pl = pr.output == null ? "" : pr.output.toLowerCase();
                if (!(pl.contains("successfully paired") || pl.contains("paired to"))) {
                    log("配对失败：请确认配对弹窗还开着、配对码和端口正确。");
                    return;
                }
                AdbRunner.Result cr = AdbRunner.runTimeout(WizardActivity.this, 15000, "connect", "127.0.0.1:" + fc);
                log("adb connect:\n" + cr.output.trim());
                String cl = cr.output == null ? "" : cr.output.toLowerCase();
                if (!cl.contains("connected to")) {
                    log("连接失败：请确认无线调试已开启、连接端口是无线调试主页显示的端口。");
                    return;
                }
                String serial = "127.0.0.1:" + fc;
                String token = randomToken();
                String apk = getPackageCodePath();
                String script = "#!/system/bin/sh\ncd /data/local/tmp/andcli\nexport CLASSPATH=" + apk
                    + "\nnohup /system/bin/app_process /system/bin com.andcli.UiDaemon >> /data/local/tmp/andcli/daemon.log 2>&1 &\necho $! > /data/local/tmp/andcli/daemon.pid\n";
                String b64 = Base64.getEncoder().encodeToString(script.getBytes(StandardCharsets.UTF_8));
                String sh = "mkdir -p /data/local/tmp/andcli; chmod 777 /data/local/tmp/andcli 2>/dev/null || true; "
                    + "rm -f /data/local/tmp/andcli/token; printf '%s' '" + token + "' > /data/local/tmp/andcli/token; chmod 644 /data/local/tmp/andcli/token; "
                    + "rm -f /data/local/tmp/andcli/start.sh; echo '" + b64 + "' | /system/bin/base64 -d > /data/local/tmp/andcli/start.sh; chmod 755 /data/local/tmp/andcli/start.sh; "
                    + "rm -f /data/local/tmp/andcli/control; echo adb > /data/local/tmp/andcli/control; chmod 644 /data/local/tmp/andcli/control; "
                    + "if [ -f /data/local/tmp/andcli/daemon.pid ]; then kill $(cat /data/local/tmp/andcli/daemon.pid) 2>/dev/null; fi; sleep 0.4; "
                    + "sh /data/local/tmp/andcli/start.sh; sleep 0.7; tail -8 /data/local/tmp/andcli/daemon.log 2>/dev/null";
                AdbRunner.Result sr = AdbRunner.runTimeout(WizardActivity.this, 20000, "-s", serial, "shell", sh);
                log("启动 daemon:\n" + sr.output.trim());
                boolean up = false;
                for (int i = 0; i < 25; i++) {
                    if (pingDaemon(token)) { up = true; break; }
                    try { Thread.sleep(200); } catch (Throwable ignored) {}
                }
                if (up) {
                    final String ftok = token;
                    prefs.edit().putString("control_mode", "adb").putString("daemon_token", ftok).commit();
                    runOnUiThread(new Runnable() { @Override public void run() {
                        CommandProvider.exportControlMode(WizardActivity.this);
                        log("✅ 配对、连接并启动 daemon 成功！控制方式已切换为 adb。");
                        toast("连接成功，daemon 已启动");
                    }});
                } else {
                    log("❌ daemon 没有启动成功，请查看上面的 daemon.log 输出。");
                }
            } catch (Throwable t) {
                log("出错: " + t);
            } finally {
                busy = false;
            }
        }}).start();
    }

    static String randomToken() {
        byte[] b = new byte[16];
        new SecureRandom().nextBytes(b);
        StringBuilder sb = new StringBuilder();
        for (byte x : b) sb.append(String.format("%02x", x & 0xff));
        return sb.toString();
    }

    boolean pingDaemon(String token) {
        Socket s = new Socket();
        try {
            s.connect(new InetSocketAddress("127.0.0.1", 17891), 500);
            s.setSoTimeout(1000);
            OutputStream os = s.getOutputStream();
            os.write(("{\"cmd\":\"ping\",\"token\":\"" + token + "\"}\n").getBytes(StandardCharsets.UTF_8));
            os.flush();
            BufferedReader r = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
            String line = r.readLine();
            return line != null && line.contains("\"ok\":true");
        } catch (Throwable t) { return false; }
        finally { try { s.close(); } catch (Throwable ignored) {} }
    }
}

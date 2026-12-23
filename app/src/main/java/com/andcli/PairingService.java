package com.andcli;

import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.IBinder;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;
import org.json.JSONObject;

/** Runs adb pair -> adb connect -> daemon start while showing progress in the pairing notification. */
public class PairingService extends Service {
    static final String ACTION_PAIR = "com.andcli.action.PAIR";
    static final String EXTRA_CODE = "code";

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        String code = intent == null ? null : intent.getStringExtra(EXTRA_CODE);
        if (code == null) { stopSelf(); return START_NOT_STICKY; }
        startForeground(PairingManager.NOTIF_ID, PairingManager.buildNotification(
            this, "正在配对…", "正在用配对码连接本机无线调试…", false, true, false));
        final String fcode = code;
        new Thread(new Runnable() { @Override public void run() {
            try { process(fcode); }
            catch (Throwable t) { PairingManager.post(PairingService.this, "配对出错", String.valueOf(t), true, true, false); }
            finally { stopForeground(false); stopSelf(); }
        }}).start();
        return START_NOT_STICKY;
    }

    void process(String code) {
        Context app = getApplicationContext();
        PairingManager.APP = app;
        SharedPreferences p = PairingManager.prefs(app);
        PairingManager.startDiscovery(app);
        String pp = waitPort(p, "pair_port", 15000);
        if (pp.isEmpty()) {
            failWithInput("没有找到配对窗口", "请确认系统“使用配对码配对设备”弹窗还开着，然后下拉通知栏重新输入配对码。");
            return;
        }
        PairingManager.post(app, "正在配对…", "配对端口 " + pp + "，正在校验配对码…", false, true, false);
        AdbRunner.Result pr = AdbRunner.runTimeout(app, 25000, "pair", "127.0.0.1:" + pp, code);
        String pl = pr.output == null ? "" : pr.output.toLowerCase();
        if (!(pl.contains("successfully paired") || pl.contains("paired to"))) {
            failWithInput("配对码不对或已过期", "请确认系统弹窗还开着，下拉通知栏点「输入配对码」重新输入 6 位配对码。");
            return;
        }
        PairingManager.post(app, "配对成功，正在连接…", "正在连接本机无线调试端口…", false, true, false);
        String cp = waitPort(p, "connect_port", 12000);
        if (cp.isEmpty()) {
            PairingManager.post(app, "已配对成功，但没找到连接端口", "请打开无线调试主页查看端口，或回到 andcli 向导重新开始。", false, false, true);
            PairingManager.stopDiscovery();
            return;
        }
        String serial = "127.0.0.1:" + cp;
        AdbRunner.Result cr = AdbRunner.runTimeout(app, 15000, "connect", serial);
        String cl = cr.output == null ? "" : cr.output.toLowerCase();
        if (!cl.contains("connected to")) {
            try { Thread.sleep(700); } catch (Throwable ignored) {}
            cr = AdbRunner.runTimeout(app, 15000, "connect", serial);
            cl = cr.output == null ? "" : cr.output.toLowerCase();
        }
        if (!cl.contains("connected to")) {
            PairingManager.post(app, "已配对，但连接失败", "无线调试连接端口 " + cp + " 连不上；请确认无线调试开着，再下拉通知栏重新输入配对码。", true, true, false);
            return;
        }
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
            + "sh /data/local/tmp/andcli/start.sh; sleep 0.6";
        PairingManager.post(app, "正在启动 daemon…", "连接已建立，正在以 shell 身份启动 daemon…", false, true, false);
        AdbRunner.runTimeout(app, 20000, "-s", serial, "shell", sh);
        boolean up = false;
        for (int i = 0; i < 25; i++) {
            if (pingDaemon(token)) { up = true; break; }
            try { Thread.sleep(200); } catch (Throwable ignored) {}
        }
        if (up) {
            p.edit().putString("control_mode", "adb").putString("daemon_token", token)
                .putBoolean("pairing_active", false).putString("pair_port", "").putString("connect_port", "").commit();
            CommandProvider.exportControlMode(app);
            PairingManager.stopDiscovery();
            PairingManager.post(app, "配对成功，daemon 已启动", "免 Root 连接已就绪，可以回到 andcli 使用。", false, false, true);
        } else {
            PairingManager.post(app, "已连接，但 daemon 启动失败", "请打开 andcli 向导查看日志后重试；下拉通知栏可重新输入配对码。", true, true, false);
        }
    }

    String waitPort(SharedPreferences p, String key, int timeoutMs) {
        long end = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < end) {
            String v = p.getString(key, "");
            if (v != null && !v.isEmpty()) return v;
            try { Thread.sleep(150); } catch (Throwable ignored) {}
        }
        return "";
    }

    void failWithInput(String title, String text) {
        PairingManager.post(this, title, text, true, true, false);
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
            os.write(("{\"cmd\":\"info\",\"token\":\"" + token + "\"}\n").getBytes(StandardCharsets.UTF_8));
            os.flush();
            BufferedReader r = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
            String line = r.readLine();
            if (line == null) return false;
            return new JSONObject(line).optBoolean("ok", false);
        } catch (Throwable t) { return false; }
        finally { try { s.close(); } catch (Throwable ignored) {} }
    }
}

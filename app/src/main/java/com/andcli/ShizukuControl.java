package com.andcli;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.ParcelFileDescriptor;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;

import moe.shizuku.server.IRemoteProcess;
import moe.shizuku.server.IShizukuService;
import rikka.shizuku.Shizuku;
import rikka.shizuku.ShizukuBinderWrapper;

/** Real in-App Shizuku integration: this App is the Shizuku client and starts the daemon as shell(uid 2000). */
public class ShizukuControl {
    public static final int REQUEST_CODE = 4242;

    public static boolean serviceAlive() {
        try { return Shizuku.pingBinder(); } catch (Throwable t) { return false; }
    }

    public static int serviceVersion() {
        try { return Shizuku.getVersion(); } catch (Throwable t) { return -1; }
    }

    public static boolean appGranted() {
        try {
            return serviceAlive() && Shizuku.checkSelfPermission() == android.content.pm.PackageManager.PERMISSION_GRANTED;
        } catch (Throwable t) { return false; }
    }

    public static void requestPermission() {
        Shizuku.requestPermission(REQUEST_CODE);
    }

    public static String randomToken() {
        byte[] b = new byte[16];
        new SecureRandom().nextBytes(b);
        StringBuilder sb = new StringBuilder();
        for (byte x : b) sb.append(String.format("%02x", x & 0xff));
        return sb.toString();
    }

    /** Runs cmd as shell via Shizuku's IShizukuService.newProcess; returns stdout/stderr text. */
    public static String runShell(String cmd, long timeoutMs) {
        IShizukuService svc = IShizukuService.Stub.asInterface(new ShizukuBinderWrapper(Shizuku.getBinder()));
        IRemoteProcess rp = null;
        ParcelFileDescriptor outFd = null, errFd = null;
        try {
            rp = svc.newProcess(new String[]{"/system/bin/sh", "-c", cmd}, null, "/data/local/tmp");
            final IRemoteProcess frp = rp;
            final StringBuilder sb = new StringBuilder();
            Thread reader = new Thread(new Runnable() { @Override public void run() {
                try {
                    ParcelFileDescriptor pfd = frp.getInputStream();
                    if (pfd != null) {
                        java.io.FileInputStream in = new java.io.FileInputStream(pfd.getFileDescriptor());
                        byte[] buf = new byte[2048];
                        int n;
                        while ((n = in.read(buf)) > 0 && sb.length() < 8000) sb.append(new String(buf, 0, n, StandardCharsets.UTF_8));
                        in.close();
                        pfd.close();
                    }
                } catch (Throwable ignored) {}
            }});
            reader.start();
            long end = System.currentTimeMillis() + timeoutMs;
            boolean done = false;
            while (System.currentTimeMillis() < end) {
                try { if (!rp.alive()) { done = true; break; } } catch (Throwable ignored) { break; }
                Thread.sleep(100);
            }
            if (!done) { try { rp.destroy(); } catch (Throwable ignored) {} }
            try { reader.join(500); } catch (Throwable ignored) {}
            return sb.toString();
        } catch (Throwable t) {
            return "error: " + t;
        } finally {
            try { if (outFd != null) outFd.close(); } catch (Throwable ignored) {}
            try { if (errFd != null) errFd.close(); } catch (Throwable ignored) {}
        }
    }

    public static boolean pingDaemon(String token) {
        Socket s = new Socket();
        try {
            s.connect(new InetSocketAddress("127.0.0.1", 17891), 500);
            s.setSoTimeout(1000);
            OutputStream os = s.getOutputStream();
            os.write(("{\"cmd\":\"info\",\"token\":\"" + token + "\"}\n").getBytes(StandardCharsets.UTF_8));
            os.flush();
            BufferedReader r = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
            String line = r.readLine();
            return line != null && new org.json.JSONObject(line).optBoolean("ok", false);
        } catch (Throwable t) { return false; }
        finally { try { s.close(); } catch (Throwable ignored) {} }
    }

    public static boolean startDaemon(Context ctx, String token) {
        Context app = ctx.getApplicationContext();
        String apk = app.getPackageCodePath();
        String script = "#!/system/bin/sh\ncd /data/local/tmp/andcli\nexport CLASSPATH=" + apk
            + "\nnohup /system/bin/app_process /system/bin com.andcli.UiDaemon >> /data/local/tmp/andcli/daemon.log 2>&1 < /dev/null &\necho $! > /data/local/tmp/andcli/daemon.pid\n";
        String b64 = Base64.getEncoder().encodeToString(script.getBytes(StandardCharsets.UTF_8));
        String cmd = "L=/data/local/tmp/andcli/shizuku_trace.log; echo BEGIN >> $L; "
            + "mkdir -p /data/local/tmp/andcli; chmod 777 /data/local/tmp/andcli 2>/dev/null || true; "
            + "rm -f /data/local/tmp/andcli/token; printf '%s' '" + token + "' > /data/local/tmp/andcli/token; chmod 644 /data/local/tmp/andcli/token; "
            + "rm -f /data/local/tmp/andcli/start.sh; echo '" + b64 + "' | /system/bin/base64 -d > /data/local/tmp/andcli/start.sh; chmod 755 /data/local/tmp/andcli/start.sh; "
            + "rm -f /data/local/tmp/andcli/control; echo shizuku > /data/local/tmp/andcli/control; chmod 644 /data/local/tmp/andcli/control; "
            + "echo files-written >> $L; "
            + "if [ -f /data/local/tmp/andcli/daemon.pid ]; then kill $(cat /data/local/tmp/andcli/daemon.pid) 2>/dev/null; fi; sleep 0.4; "
            + "echo killed-old >> $L; cd /data/local/tmp/andcli; export CLASSPATH='" + apk + "'; "
            + "setsid /system/bin/app_process /system/bin com.andcli.UiDaemon >> /data/local/tmp/andcli/daemon.log 2>&1 < /dev/null & echo $! > /data/local/tmp/andcli/daemon.pid; "
            + "echo launched pid=$(cat /data/local/tmp/andcli/daemon.pid) >> $L; sleep 1.0; echo END >> $L";
        runShell(cmd, 8000);
        boolean up = false;
        for (int i = 0; i < 25; i++) {
            if (pingDaemon(token)) { up = true; break; }
            try { Thread.sleep(200); } catch (Throwable ignored) {}
        }
        if (up) {
            SharedPreferences p = app.getSharedPreferences(MainActivity.PREFS, Context.MODE_PRIVATE);
            p.edit().putString("control_mode", "shizuku").putString("daemon_token", token).commit();
            CommandProvider.exportControlMode(app);
        }
        return up;
    }
}

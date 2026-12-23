package com.andcli;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.os.Process;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.PrintWriter;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

/**
 * Shell/ADB command entry inside the APK.
 *
 * Usage:
 *   content call --uri content://com.andcli/exec --method exec --arg '{"cmd":"observe","display":6}'
 *   content call --uri content://com.andcli/exec --method text --arg '充电桩'
 *   content call --uri content://com.andcli/exec --method observe --arg '{"display":6}'
 */
public class CommandProvider extends ContentProvider {
    static final int DAEMON_PORT = 17891;
    static final String TOKEN_FILE = "/data/local/tmp/andcli/token";

    static String readTokenFile() {
        try {
            File f = new File(TOKEN_FILE);
            if (!f.exists()) return "";
            FileInputStream in = new FileInputStream(f);
            byte[] buf = new byte[(int) Math.min(256, f.length())];
            int n = in.read(buf);
            in.close();
            if (n <= 0) return "";
            return new String(buf, 0, n, StandardCharsets.UTF_8).trim();
        } catch (Throwable t) { return ""; }
    }

    @Override public boolean onCreate() { return true; }
    @Override public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) { return null; }
    @Override public String getType(Uri uri) { return "application/json"; }
    @Override public Uri insert(Uri uri, ContentValues values) { return null; }
    @Override public int delete(Uri uri, String selection, String[] selectionArgs) { return 0; }
    @Override public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) { return 0; }

    static final String PREFS = "andcli_settings";

    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    static int clamp(int v, int lo, int hi, int def) {
        if (v < lo || v > hi) return def;
        return v;
    }

    static String settingsJson(Context c) {
        SharedPreferences p = prefs(c);
        String action = p.getString("close_action", "hide");
        if (!"destroy".equals(action) && !"stop_app".equals(action)) action = "hide";
        int width = clamp(p.getInt("width", 300), 120, 1000, 300);
        int x = clamp(p.getInt("x", 30), 0, 2400, 30);
        int y = clamp(p.getInt("y", 260), 0, 2400, 260);
        int opacity = clamp(p.getInt("opacity", 100), 30, 100, 100);
        String cm = p.getString("control_mode", "auto");
        if (!"root".equals(cm) && !"shizuku".equals(cm) && !"adb".equals(cm) && !"shell".equals(cm)) cm = "auto";
        return "{\"ok\":true,\"cmd\":\"settings\""
            + ",\"close_action\":\"" + esc(action) + "\""
            + ",\"control_mode\":\"" + esc(cm) + "\""
            + ",\"width\":" + width
            + ",\"x\":" + x + ",\"y\":" + y
            + ",\"opacity\":" + opacity + "}";
    }

    static void exportControlMode(Context c) {
        try {
            String cm = prefs(c).getString("control_mode", "auto");
            if (!"root".equals(cm) && !"shizuku".equals(cm) && !"adb".equals(cm) && !"shell".equals(cm)) cm = "auto";
            File f = new File("/data/local/tmp/andcli/control");
            File d = f.getParentFile();
            if (d != null && !d.exists()) d.mkdirs();
            java.io.FileOutputStream fos = new java.io.FileOutputStream(f, false);
            fos.write((cm + "\n").getBytes(StandardCharsets.UTF_8));
            fos.close();
            try { f.setReadable(true, false); } catch (Throwable ignored) {}
        } catch (Throwable ignored) {}
    }

    @Override
    public Bundle call(String method, String arg, Bundle extras) {
        Bundle out = new Bundle();
        int uid = Binder.getCallingUid();
        if (uid != Process.myUid() && uid != 0 && uid != 2000) {
            out.putBoolean("ok", false);
            out.putString("result", "{\"ok\":false,\"code\":\"forbidden\",\"error\":\"provider is restricted to shell/root/self\"}");
            return out;
        }
        if ("settings".equals(method) || "get_settings".equals(method)) {
            Context c = getContext();
            String json = settingsJson(c);
            out.putBoolean("ok", true);
            out.putString("result", json);
            return out;
        }
        if ("settings_set".equals(method) || "set_settings".equals(method)) {
            Context c = getContext();
            try {
                String a = arg == null ? "" : arg.trim();
                if (extras != null) {
                    if (a.isEmpty()) a = extras.getString("json", "");
                    if (a.isEmpty()) a = extras.getString("arg", "");
                }
                JSONObject j = new JSONObject(a);
                SharedPreferences.Editor e = prefs(c).edit();
                if (j.has("close_action")) {
                    String act = j.optString("close_action", "hide");
                    if (!"destroy".equals(act) && !"stop_app".equals(act)) act = "hide";
                    e.putString("close_action", act);
                }
                if (j.has("width")) e.putInt("width", clamp(j.optInt("width", 300), 120, 1000, 300));
                if (j.has("x")) e.putInt("x", clamp(j.optInt("x", 30), 0, 2400, 30));
                if (j.has("y")) e.putInt("y", clamp(j.optInt("y", 260), 0, 2400, 260));
                if (j.has("opacity")) e.putInt("opacity", clamp(j.optInt("opacity", 100), 30, 100, 100));
                if (j.has("control_mode")) {
                    String cm = j.optString("control_mode", "auto");
                    if (!"root".equals(cm) && !"shizuku".equals(cm) && !"adb".equals(cm) && !"shell".equals(cm)) cm = "auto";
                    e.putString("control_mode", cm);
                }
                e.apply();
                exportControlMode(c);
                out.putBoolean("ok", true);
                out.putString("result", settingsJson(c));
            } catch (Throwable t) {
                out.putBoolean("ok", false);
                out.putString("result", "{\"ok\":false,\"error\":\"bad_settings\"}");
            }
            return out;
        }
        String raw = arg;
        if (raw == null || raw.isEmpty()) {
            if (extras != null) raw = extras.getString("json");
            if (raw == null && extras != null) raw = extras.getString("arg");
        }
        String req;
        if ("exec".equals(method) || "run".equals(method) || "cmd".equals(method) || method == null) {
            req = raw;
        } else {
            req = buildRequest(method, raw);
        }
        if (req == null || req.trim().isEmpty()) {
            out.putBoolean("ok", false);
            out.putString("result", "{\"ok\":false,\"error\":\"missing command json\"}");
            return out;
        }
        String resp = forward(req.trim());
        boolean ok = resp != null && resp.contains("\"ok\":true");
        out.putBoolean("ok", ok);
        out.putString("result", resp == null ? "{\"ok\":false,\"error\":\"daemon_not_reachable\",\"hint\":\"run andcli start or start com.andcli.UiDaemon\"}" : resp);
        return out;
    }

    static String buildRequest(String method, String arg) {
        String a = arg == null ? "" : arg.trim();
        StringBuilder sb = new StringBuilder("{\"cmd\":\"").append(esc(method)).append("\"");
        if (a.startsWith("{")) {
            String rest = a.substring(1).trim();
            if (rest.startsWith("}")) return sb.append("}").toString();
            return sb.append(",").append(rest).toString();
        }
        if (!a.isEmpty()) {
            if ("text".equals(method)) sb.append(",\"text\":\"").append(esc(a)).append("\"");
            else if ("launch".equals(method)) sb.append(",\"package\":\"").append(esc(a)).append("\"");
            else if ("key".equals(method)) {
                if (a.matches("\\d+")) sb.append(",\"code\":").append(a);
                else sb.append(",\"name\":\"").append(esc(a)).append("\"");
            } else sb.append(",\"arg\":\"").append(esc(a)).append("\"");
        }
        return sb.append("}").toString();
    }

    static String forward(String requestJson) {
        Socket s = new Socket();
        try {
            String req = requestJson == null ? "" : requestJson.trim();
            String tok = readTokenFile();
            if (!tok.isEmpty() && req.startsWith("{") && req.endsWith("}")) {
                String inner = req.substring(1, req.length() - 1).trim();
                req = "{\"token\":\"" + esc(tok) + "\"" + (inner.isEmpty() ? "" : "," + inner) + "}";
            }
            s.connect(new java.net.InetSocketAddress(InetAddress.getByName("127.0.0.1"), DAEMON_PORT), 3000);
            s.setSoTimeout(35000);
            s.setTcpNoDelay(true);
            OutputStream os = s.getOutputStream();
            os.write((req + "\n").getBytes(StandardCharsets.UTF_8));
            os.flush();
            BufferedReader r = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
            return r.readLine();
        } catch (Throwable t) {
            return null;
        } finally {
            try { s.close(); } catch (Throwable ignored) {}
        }
    }

    static String esc(String s) {
        if (s == null) return "";
        StringBuilder b = new StringBuilder(s.length() + 8);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': b.append("\\\""); break;
                case '\\': b.append("\\\\"); break;
                case '\n': b.append("\\n"); break;
                case '\r': b.append("\\r"); break;
                case '\t': b.append("\\t"); break;
                default:
                    if (c < 0x20) b.append(String.format("\\u%04x", (int) c));
                    else b.append(c);
            }
        }
        return b.toString();
    }
}

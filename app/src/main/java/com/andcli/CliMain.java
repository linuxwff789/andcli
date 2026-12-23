package com.andcli;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Native CLI entry inside the APK. Run via:
 *   CLASSPATH=<base.apk> app_process /system/bin com.andcli.CliMain observe --display 6
 *
 * Uses the same JSON protocol as the Termux `andcli` script on 127.0.0.1:17891.
 */
public class CliMain {
    static final int PORT = 17891;
    static final Set<String> BOOL_FLAGS = new HashSet<>(Arrays.asList(
            "verify", "texts", "change", "idle", "all", "text-only", "pretty", "help"));

    public static void main(String[] args) throws Exception {
        if (args.length == 0 || "--help".equals(args[0]) || "-h".equals(args[0])) {
            usage();
            return;
        }
        String cmd = args[0];
        List<String> pos = new ArrayList<>();
        Map<String, String> opts = new LinkedHashMap<>();
        Set<String> flags = new HashSet<>();
        for (int i = 1; i < args.length; i++) {
            String a = args[i];
            if (a.startsWith("--")) {
                String k = a.substring(2);
                if (BOOL_FLAGS.contains(k)) flags.add(k);
                else if (i + 1 < args.length) opts.put(k, args[++i]);
                else flags.add(k);
            } else pos.add(a);
        }
        if ("exec".equals(cmd)) {
            if (pos.isEmpty()) { System.err.println("exec needs a JSON request"); System.exit(2); }
            printAndExit(call(pos.get(0), 35000));
        }
        if ("stats".equals(cmd)) {
            String info = call("{\"cmd\":\"info\"}", 10000);
            String vd = call("{\"cmd\":\"vdisplay_list\"}", 10000);
            String ka = call("{\"cmd\":\"keepawake\",\"action\":\"status\"}", 10000);
            String ov = call("{\"cmd\":\"overlay_status\"}", 10000);
            StringBuilder sb = new StringBuilder("{\"ok\":true,\"cmd\":\"stats\",\"daemon\":")
                    .append(info).append(",\"vdisplays\":").append(vd)
                    .append(",\"keepawake\":").append(ka).append(",\"overlay\":").append(ov).append("}");
            printAndExit(sb.toString());
        }
        if ("find".equals(cmd)) {
            if (pos.isEmpty()) err("usage: find <text> [--display N] [--max N]");
            JSONObject req = new JSONObject();
            req.put("cmd", "observe");
            req.put("display", intOpt(opts, "display", 0));
            req.put("max", intOpt(opts, "max", 400));
            String resp = call(req.toString(), 15000);
            JSONObject o;
            try { o = new JSONObject(resp); } catch (Exception e) { printAndExit(resp); return; }
            if (!o.optBoolean("ok", false)) printAndExit(resp);
            String needle = pos.get(0).toLowerCase();
            JSONArray hits = new JSONArray();
            JSONArray elems = o.optJSONArray("elements");
            if (elems != null) {
                for (int i = 0; i < elems.length(); i++) {
                    JSONObject e = elems.getJSONObject(i);
                    String hay = (e.optString("text", "") + " " + e.optString("desc", "") + " " + e.optString("id", "")).toLowerCase();
                    if (hay.contains(needle)) hits.put(e);
                }
            }
            JSONObject out = new JSONObject();
            out.put("ok", true);
            out.put("cmd", "find");
            out.put("query", pos.get(0));
            out.put("display", intOpt(opts, "display", 0));
            out.put("count", hits.length());
            out.put("elements", hits);
            if (o.has("snapshot")) out.put("snapshot", o.get("snapshot"));
            if (o.has("focus")) out.put("focus", o.get("focus"));
            if (o.has("timing")) out.put("timing", o.get("timing"));
            printAndExit(out.toString());
        }

        JSONObject req = build(cmd, pos, opts, flags);
        if (req == null) { usage(); System.exit(2); }
        int timeout = 35000;
        if (req.has("timeout")) timeout = Math.max(timeout, req.optInt("timeout", 5000) + 5000);
        String resp = call(req.toString(), timeout);
        if ("ocr".equals(cmd) && flags.contains("text-only")) {
            try {
                JSONObject o = new JSONObject(resp);
                JSONArray lines = o.optJSONArray("lines");
                if (lines != null) for (int i = 0; i < lines.length(); i++) {
                    System.out.println(lines.getJSONObject(i).optString("text", ""));
                }
                return;
            } catch (Exception ignored) {}
        }
        printAndExit(resp);
    }

    static JSONObject build(String cmd, List<String> pos, Map<String, String> opts, Set<String> flags) throws Exception {
        JSONObject r = new JSONObject();
        switch (cmd) {
            case "ping":
            case "info":
            case "vdisplay_list":
            case "overlay_status":
            case "power_info":
                r.put("cmd", cmd);
                return r;
            case "observe":
                r.put("cmd", "observe");
                r.put("display", intOpt(opts, "display", 0));
                if (opts.containsKey("max")) r.put("max", Integer.parseInt(opts.get("max")));
                if (opts.containsKey("depth")) r.put("depth", Integer.parseInt(opts.get("depth")));
                if (opts.containsKey("filter")) r.put("filter", opts.get("filter"));
                if (flags.contains("texts")) r.put("texts", true);
                return r;
            case "tap":
                r.put("cmd", "tap");
                if (pos.isEmpty()) return null;
                if (pos.get(0).startsWith("@")) r.put("ref", pos.get(0));
                else {
                    if (pos.size() < 2) return null;
                    r.put("x", Integer.parseInt(pos.get(0)));
                    r.put("y", Integer.parseInt(pos.get(1)));
                }
                if (opts.containsKey("display")) r.put("display", Integer.parseInt(opts.get("display")));
                if (opts.containsKey("hold")) r.put("hold", Integer.parseInt(opts.get("hold")));
                if (flags.contains("verify")) r.put("verify", true);
                if (flags.contains("wait-change")) r.put("wait_change", true);
                if (opts.containsKey("wait-timeout")) r.put("wait_timeout", Integer.parseInt(opts.get("wait-timeout")));
                addStable(r, flags, opts);
                return r;
            case "tap-text":
                if (pos.isEmpty()) return null;
                r.put("cmd", "tap_text");
                r.put("text", String.join(" ", pos));
                r.put("display", intOpt(opts, "display", 0));
                if (flags.contains("exact")) r.put("exact", true);
                if (opts.containsKey("find-timeout")) r.put("find_timeout", Integer.parseInt(opts.get("find-timeout")));
                if (flags.contains("wait-change")) r.put("wait_change", true);
                if (opts.containsKey("wait-timeout")) r.put("wait_timeout", Integer.parseInt(opts.get("wait-timeout")));
                addStable(r, flags, opts);
                return r;
            case "swipe":
                if (pos.size() < 4) return null;
                r.put("cmd", "swipe");
                r.put("x1", Integer.parseInt(pos.get(0)));
                r.put("y1", Integer.parseInt(pos.get(1)));
                r.put("x2", Integer.parseInt(pos.get(2)));
                r.put("y2", Integer.parseInt(pos.get(3)));
                r.put("display", intOpt(opts, "display", 0));
                if (opts.containsKey("ms")) r.put("ms", Integer.parseInt(opts.get("ms")));
                if (flags.contains("verify")) r.put("verify", true);
                if (flags.contains("wait-change")) r.put("wait_change", true);
                if (opts.containsKey("wait-timeout")) r.put("wait_timeout", Integer.parseInt(opts.get("wait-timeout")));
                addStable(r, flags, opts);
                return r;
            case "key":
                if (pos.isEmpty()) return null;
                r.put("cmd", "key");
                if (pos.get(0).matches("\\d+")) r.put("code", Integer.parseInt(pos.get(0)));
                else r.put("name", pos.get(0));
                r.put("display", intOpt(opts, "display", 0));
                if (flags.contains("verify")) r.put("verify", true);
                if (flags.contains("wait-change")) r.put("wait_change", true);
                if (opts.containsKey("wait-timeout")) r.put("wait_timeout", Integer.parseInt(opts.get("wait-timeout")));
                addStable(r, flags, opts);
                return r;
            case "text":
                r.put("cmd", "text");
                r.put("text", String.join(" ", pos));
                r.put("display", intOpt(opts, "display", 0));
                if (opts.containsKey("ref")) r.put("ref", opts.get("ref"));
                return r;
            case "launch":
                if (pos.isEmpty()) return null;
                r.put("cmd", "launch");
                r.put("package", pos.get(0));
                r.put("display", intOpt(opts, "display", 0));
                return r;
            case "screenshot":
                r.put("cmd", "screenshot");
                r.put("display", intOpt(opts, "display", 0));
                if (!pos.isEmpty()) r.put("path", pos.get(0));
                return r;
            case "ocr":
                r.put("cmd", "ocr");
                r.put("display", intOpt(opts, "display", 0));
                return r;
            case "wait":
                r.put("cmd", "wait");
                r.put("display", intOpt(opts, "display", 0));
                if (flags.contains("change")) r.put("change", true);
                if (flags.contains("idle")) r.put("idle", true);
                if (flags.contains("stable")) r.put("stable", true);
                if (opts.containsKey("text")) r.put("text", opts.get("text"));
                if (opts.containsKey("gone")) r.put("gone", opts.get("gone"));
                if (opts.containsKey("timeout")) r.put("timeout", Integer.parseInt(opts.get("timeout")));
                if (opts.containsKey("quiet")) r.put("quiet", Integer.parseInt(opts.get("quiet")));
                if (opts.containsKey("poll")) r.put("poll", Integer.parseInt(opts.get("poll")));
                if (opts.containsKey("interval")) r.put("interval", Integer.parseInt(opts.get("interval")));
                if (opts.containsKey("samples")) r.put("samples", Integer.parseInt(opts.get("samples")));
                return r;
            case "vdisplay":
                if (pos.isEmpty()) return null;
                String sub = pos.get(0);
                if ("create".equals(sub)) {
                    r.put("cmd", "vdisplay_create");
                    for (String k : new String[]{"width", "height", "dpi"}) if (opts.containsKey(k)) r.put(k, Integer.parseInt(opts.get(k)));
                    if (opts.containsKey("idle-timeout")) r.put("idle_timeout", Long.parseLong(opts.get("idle-timeout")));
                    return r;
                }
                if ("destroy".equals(sub)) {
                    if (flags.contains("all")) { r.put("cmd", "vdisplay_destroy"); r.put("all", true); return r; }
                    if (pos.size() < 2) return null;
                    r.put("cmd", "vdisplay_destroy");
                    r.put("display", Integer.parseInt(pos.get(1)));
                    return r;
                }
                if ("list".equals(sub)) { r.put("cmd", "vdisplay_list"); return r; }
                return null;
            case "overlay":
                if (pos.isEmpty()) return null;
                String os = pos.get(0);
                if ("show".equals(os)) {
                    r.put("cmd", "overlay_show");
                    for (String k : new String[]{"display", "x", "y", "width", "height"}) if (opts.containsKey(k)) r.put(k, Integer.parseInt(opts.get(k)));
                    return r;
                }
                if ("hide".equals(os)) { r.put("cmd", "overlay_hide"); return r; }
                if ("status".equals(os)) { r.put("cmd", "overlay_status"); return r; }
                if ("reload".equals(os)) { r.put("cmd", "overlay_reload"); return r; }
                return null;
            case "settings":
                if (!pos.isEmpty() && ("set".equals(pos.get(0)) || "update".equals(pos.get(0)))) {
                    r.put("cmd", "settings_set");
                    for (int i = 1; i < pos.size(); i++) {
                        String[] kv = pos.get(i).split("=", 2);
                        if (kv.length != 2) continue;
                        String k = kv[0].replace('-', '_');
                        if ("close_action".equals(k)) r.put(k, kv[1]);
                        else if ("width".equals(k) || "x".equals(k) || "y".equals(k) || "opacity".equals(k)) r.put(k, Integer.parseInt(kv[1]));
                    }
                    return r;
                }
                r.put("cmd", "settings");
                return r;
            case "keepawake":
                r.put("cmd", "keepawake");
                r.put("action", pos.isEmpty() ? "status" : pos.get(0));
                return r;
            case "sh":
                r.put("cmd", "sh");
                r.put("cmdline", String.join(" ", pos));
                return r;
            default:
                return null;
        }
    }

    static void addStable(JSONObject r, Set<String> flags, Map<String, String> opts) throws Exception {
        if (flags.contains("wait-stable")) r.put("wait_stable", true);
        for (String k : new String[]{"stable-timeout", "change-timeout"}) {
            if (opts.containsKey(k)) r.put(k.replace('-', '_'), Integer.parseInt(opts.get(k)));
        }
        for (String k : new String[]{"quiet", "interval", "samples"}) {
            if (opts.containsKey(k)) r.put(k, Integer.parseInt(opts.get(k)));
        }
    }

    static int intOpt(Map<String, String> opts, String key, int def) {
        try { return opts.containsKey(key) ? Integer.parseInt(opts.get(key)) : def; } catch (Exception e) { return def; }
    }

    static String call(String requestJson, int timeoutMs) {
        Socket s = new Socket();
        try {
            String req = requestJson == null ? "" : requestJson.trim();
            String tok = CommandProvider.readTokenFile();
            if (!tok.isEmpty() && req.startsWith("{") && req.endsWith("}")) {
                String inner = req.substring(1, req.length() - 1).trim();
                req = "{\"token\":\"" + CommandProvider.esc(tok) + "\"" + (inner.isEmpty() ? "" : "," + inner) + "}";
            }
            s.connect(new java.net.InetSocketAddress(InetAddress.getByName("127.0.0.1"), PORT), 3000);
            s.setSoTimeout(timeoutMs);
            s.setTcpNoDelay(true);
            OutputStream os = s.getOutputStream();
            os.write((req + "\n").getBytes(StandardCharsets.UTF_8));
            os.flush();
            BufferedReader r = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
            String line = r.readLine();
            return line == null ? "{\"ok\":false,\"error\":\"empty_response\"}" : line;
        } catch (Throwable t) {
            return "{\"ok\":false,\"error\":\"daemon_not_reachable\",\"detail\":\"" + t.toString().replace("\"", "'") + "\"}";
        } finally {
            try { s.close(); } catch (Throwable ignored) {}
        }
    }

    static void printAndExit(String resp) {
        System.out.println(resp);
        System.out.flush();
        boolean ok;
        try { ok = new JSONObject(resp).optBoolean("ok", false); }
        catch (Exception e) { ok = resp.startsWith("{\"ok\":true"); }
        if (!ok) System.exit(1);
    }

    static void err(String msg) {
        System.out.println("{\"ok\":false,\"error\":\"" + msg.replace("\"", "'") + "\"}");
        System.exit(2);
    }

    static void usage() {
        System.out.println("andcli (APK native CLI)\n"
                + "usage: CliMain <command> [args] [--display N] [--verify] ...\n"
                + "commands: observe find tap tap-text swipe key text launch wait screenshot ocr\n"
                + "  wait --stable | tap/swipe/key/tap-text --wait-stable\n"
                + "          vdisplay create|destroy|list overlay show|hide|status|reload keepawake\n"
                + "          settings [set close_action=... width=300 ...]\n"
                + "          info stats sh exec '<json>' ping\n"
                + "examples:\n"
                + "  CliMain observe --display 6\n"
                + "  CliMain tap @e12 --display 6 --verify\n"
                + "  CliMain ocr --display 6 --text-only\n");
    }
}

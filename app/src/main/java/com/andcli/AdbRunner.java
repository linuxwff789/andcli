package com.andcli;

import android.content.Context;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

public class AdbRunner {
    public static class Result {
        public final int code;
        public final String output;
        Result(int code, String output) { this.code = code; this.output = output; }
        public boolean ok() { return code == 0; }
    }

    public static File binary(Context c) {
        return new File(c.getApplicationInfo().nativeLibraryDir, "libadb.so");
    }

    public static Result run(Context c, String... args) {
        return runTimeout(c, 20000, args);
    }

    public static Result runTimeout(Context c, int timeoutMs, String... args) {
        try {
            File bin = binary(c);
            if (!bin.exists()) return new Result(-1, "missing bundled adb: " + bin.getAbsolutePath());
            File home = new File(c.getFilesDir(), "adbhome");
            if (!home.exists()) home.mkdirs();
            File adir = new File(home, ".android");
            if (!adir.exists()) adir.mkdirs();
            List<String> cmd = new ArrayList<>();
            cmd.add(bin.getAbsolutePath());
            for (String a : args) cmd.add(a);
            ProcessBuilder pb = new ProcessBuilder(cmd);
            Map<String, String> env = pb.environment();
            env.put("HOME", home.getAbsolutePath());
            env.put("ANDROID_USER_HOME", adir.getAbsolutePath());
            env.put("PATH", "/system/bin:/system/xbin");
            env.put("LD_LIBRARY_PATH", c.getApplicationInfo().nativeLibraryDir);
            env.put("ADB_MDNS_OPENSCREEN", "0");
            pb.redirectErrorStream(true);
            final Process p = pb.start();
            try { p.getOutputStream().close(); } catch (Throwable ignored) {}
            final ByteArrayOutputStream bos = new ByteArrayOutputStream();
            Thread t = new Thread(new Runnable() {
                @Override public void run() {
                    try {
                        InputStream in = p.getInputStream();
                        byte[] b = new byte[4096];
                        int n;
                        while ((n = in.read(b)) > 0) {
                            bos.write(b, 0, n);
                            if (bos.size() > 200000) break;
                        }
                    } catch (Throwable ignored) {}
                }
            });
            t.start();
            boolean done = p.waitFor(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS);
            if (!done) { try { p.destroyForcibly(); } catch (Throwable ignored) {} }
            try { t.join(1000); } catch (Throwable ignored) {}
            String out = new String(bos.toByteArray(), "UTF-8");
            return new Result(done ? p.exitValue() : -1, out);
        } catch (Throwable t) {
            return new Result(-1, "adb run failed: " + t);
        }
    }

    public static String version(Context c) {
        Result r = runTimeout(c, 8000, "version");
        String s = r.output == null ? "" : r.output.trim();
        if (s.isEmpty()) return "exit=" + r.code;
        int nl = s.indexOf('\n');
        return nl > 0 ? s.substring(0, nl) : s;
    }
}

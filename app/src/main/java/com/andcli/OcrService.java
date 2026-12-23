package com.andcli;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.IBinder;
import android.os.SystemClock;

import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.text.Text;
import com.google.mlkit.vision.text.TextRecognition;
import com.google.mlkit.vision.text.TextRecognizer;
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions;
import com.google.mlkit.vision.text.latin.TextRecognizerOptions;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.atomic.AtomicInteger;

public class OcrService extends Service {
    static final int PORT = 17892;
    private volatile boolean running = true;
    private ServerSocket server;
    private Thread thread;
    private TextRecognizer chinese;
    private TextRecognizer latin;
    private ExecutorService pool;
    private ScheduledExecutorService idleExec;
    private final AtomicInteger active = new AtomicInteger(0);
    private volatile long lastUsedAt = SystemClock.elapsedRealtime();
    private volatile long idleTimeoutMs = 120000L;

    static class Line {
        String text;
        float conf;
        int l, t, r, b;
        boolean cjk;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        String id = "andcli_ocr";
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        NotificationChannel ch = new NotificationChannel(id, "andcli OCR", NotificationManager.IMPORTANCE_LOW);
        nm.createNotificationChannel(ch);
        Intent launch = new Intent(this, MainActivity.class);
        PendingIntent pi = PendingIntent.getActivity(this, 0, launch, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification n = new Notification.Builder(this, id)
                .setContentTitle("andcli OCR")
                .setContentText("ML Kit OCR service listening on 127.0.0.1:17892")
                .setSmallIcon(android.R.drawable.ic_menu_view)
                .setContentIntent(pi)
                .setOngoing(true)
                .build();
        startForeground(1, n);
        chinese = TextRecognition.getClient(new ChineseTextRecognizerOptions.Builder().build());
        latin = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS);
        pool = Executors.newFixedThreadPool(2);
        idleExec = Executors.newSingleThreadScheduledExecutor();
        idleExec.scheduleAtFixedRate(new Runnable() {
            @Override public void run() {
                try {
                    if (running && active.get() == 0 && SystemClock.elapsedRealtime() - lastUsedAt > idleTimeoutMs) {
                        stopSelf();
                    }
                } catch (Throwable ignored) {}
            }
        }, 1, 1, TimeUnit.SECONDS);
        thread = new Thread(new Runnable() {
            @Override public void run() { serve(); }
        }, "andcli-ocr-server");
        thread.start();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        lastUsedAt = SystemClock.elapsedRealtime();
        if (intent != null) {
            long v = intent.getLongExtra("idle_ms", 0L);
            if (v <= 0) v = intent.getIntExtra("idle_ms", 0);
            if (v > 0) idleTimeoutMs = v;
        }
        return START_NOT_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }

    @Override
    public void onDestroy() {
        running = false;
        try { if (server != null) server.close(); } catch (Throwable ignored) {}
        try { if (chinese != null) chinese.close(); } catch (Throwable ignored) {}
        try { if (latin != null) latin.close(); } catch (Throwable ignored) {}
        try { if (pool != null) pool.shutdownNow(); } catch (Throwable ignored) {}
        try { if (idleExec != null) idleExec.shutdownNow(); } catch (Throwable ignored) {}
        super.onDestroy();
    }

    private void serve() {
        try {
            server = new ServerSocket(PORT, 16, InetAddress.getByName("127.0.0.1"));
            while (running) {
                final Socket s;
                try { s = server.accept(); } catch (Throwable t) { if (!running) break; continue; }
                try {
                    s.setTcpNoDelay(true);
                    handle(s);
                } catch (Throwable t) {
                    try { sendError(s, t.toString()); } catch (Throwable ignored) {}
                } finally {
                    try { s.close(); } catch (Throwable ignored) {}
                }
            }
        } catch (Throwable t) {
            // port in use / bind failed
        }
    }

    private void handle(Socket s) throws Exception {
        DataInputStream in = new DataInputStream(new BufferedInputStream(s.getInputStream()));
        String line = readLine(in);
        if (line == null || !line.contains("\"ocr\"")) {
            sendError(s, "bad_request");
            return;
        }
        int len = in.readInt();
        if (len <= 0 || len > 30 * 1024 * 1024) {
            sendError(s, "bad_image_length");
            return;
        }
        byte[] data = new byte[len];
        in.readFully(data);
        active.incrementAndGet();
        lastUsedAt = SystemClock.elapsedRealtime();
        long t0 = System.currentTimeMillis();
        Bitmap bmp = BitmapFactory.decodeByteArray(data, 0, len);
        if (bmp == null) {
            sendError(s, "decode_failed");
            return;
        }
        String json;
        try {
            json = recognize(bmp, t0);
        } finally {
            try { bmp.recycle(); } catch (Throwable ignored) {}
            active.decrementAndGet();
            lastUsedAt = SystemClock.elapsedRealtime();
        }
        OutputStream out = s.getOutputStream();
        out.write(json.getBytes(StandardCharsets.UTF_8));
        out.write('\n');
        out.flush();
    }

    private String recognize(final Bitmap bmp, final long t0) throws Exception {
        final InputImage image = InputImage.fromBitmap(bmp, 0);
        Future<Text> f1 = pool.submit(new java.util.concurrent.Callable<Text>() {
            @Override public Text call() throws Exception {
                return com.google.android.gms.tasks.Tasks.await(chinese.process(image), 15, TimeUnit.SECONDS);
            }
        });
        Future<Text> f2 = pool.submit(new java.util.concurrent.Callable<Text>() {
            @Override public Text call() throws Exception {
                return com.google.android.gms.tasks.Tasks.await(latin.process(image), 15, TimeUnit.SECONDS);
            }
        });
        Text tc = null, tl = null;
        Throwable e1 = null, e2 = null;
        try { tc = f1.get(16, TimeUnit.SECONDS); } catch (Throwable t) { e1 = t; }
        try { tl = f2.get(16, TimeUnit.SECONDS); } catch (Throwable t) { e2 = t; }
        if (tc == null && tl == null) {
            throw new RuntimeException("ocr failed: " + (e1 != null ? e1 : e2));
        }
        List<Line> lines = new ArrayList<>();
        collect(tc, lines);
        collect(tl, lines);
        lines.sort((a, b) -> a.t != b.t ? Integer.compare(a.t, b.t) : Integer.compare(a.l, b.l));
        long ms = System.currentTimeMillis() - t0;
        StringBuilder sb = new StringBuilder(4096);
        sb.append("{\"ok\":true,\"cmd\":\"ocr\",\"engine\":\"mlkit\",\"width\":").append(bmp.getWidth())
          .append(",\"height\":").append(bmp.getHeight()).append(",\"count\":").append(lines.size())
          .append(",\"ocr_ms\":").append(ms).append(",\"lines\":[");
        for (int i = 0; i < lines.size(); i++) {
            if (i > 0) sb.append(",");
            Line l = lines.get(i);
            sb.append("{\"text\":\"").append(esc(l.text)).append("\"")
              .append(",\"conf\":").append(Math.round(l.conf * 10) / 10.0)
              .append(",\"bounds\":[").append(l.l).append(",").append(l.t).append(",").append(l.r).append(",").append(l.b).append("]")
              .append(",\"center\":[").append((l.l + l.r) / 2).append(",").append((l.t + l.b) / 2).append("]}");
        }
        sb.append("]}");
        return sb.toString();
    }

    private void collect(Text text, List<Line> out) {
        if (text == null) return;
        for (Text.TextBlock block : text.getTextBlocks()) {
            for (Text.Line ln : block.getLines()) {
                android.graphics.Rect box = ln.getBoundingBox();
                String value = ln.getText() == null ? "" : ln.getText().trim();
                if (box == null || value.isEmpty()) continue;
                Line nl = new Line();
                nl.text = value;
                nl.l = box.left; nl.t = box.top; nl.r = box.right; nl.b = box.bottom;
                Float c = ln.getConfidence();
                nl.conf = c == null ? 0f : c * 100f;
                for (int i = 0; i < value.length(); i++) {
                    char ch = value.charAt(i);
                    if (ch >= 0x4e00 && ch <= 0x9fff) { nl.cjk = true; break; }
                }
                addLine(out, nl);
            }
        }
    }

    private void addLine(List<Line> out, Line nl) {
        for (int i = 0; i < out.size(); i++) {
            Line ex = out.get(i);
            double overlap = overlapRatio(ex, nl);
            if (overlap > 0.5) {
                boolean preferNew;
                if (nl.cjk != ex.cjk) preferNew = nl.cjk;
                else preferNew = nl.conf > ex.conf;
                if (preferNew) out.set(i, nl);
                return;
            }
        }
        out.add(nl);
    }

    private double overlapRatio(Line a, Line b) {
        int l = Math.max(a.l, b.l), t = Math.max(a.t, b.t);
        int r = Math.min(a.r, b.r), bo = Math.min(a.b, b.b);
        int iw = r - l, ih = bo - t;
        if (iw <= 0 || ih <= 0) return 0;
        double inter = (double) iw * ih;
        double areaA = (double) (a.r - a.l) * (a.b - a.t);
        double areaB = (double) (b.r - b.l) * (b.b - b.t);
        double minArea = Math.min(areaA, areaB);
        return minArea <= 0 ? 0 : inter / minArea;
    }

    private static String readLine(InputStream in) throws Exception {
        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
        int b;
        while ((b = in.read()) != -1) {
            if (b == '\n') break;
            if (b != '\r') bos.write(b);
            if (bos.size() > 65536) return null;
        }
        if (b == -1 && bos.size() == 0) return null;
        return new String(bos.toByteArray(), StandardCharsets.UTF_8);
    }

    private static void sendError(Socket s, String msg) throws Exception {
        OutputStream out = s.getOutputStream();
        out.write(("{\"ok\":false,\"error\":\"" + esc(msg) + "\"}\n").getBytes(StandardCharsets.UTF_8));
        out.flush();
    }

    private static String esc(String s) {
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

package com.andcli;

import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.UiAutomation;
import android.content.AttributionSource;
import android.content.Context;
import android.content.ContextWrapper;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.view.Surface;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Build;
import android.os.Bundle;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.util.SparseArray;
import android.view.InputEvent;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

public class UiDaemon {
    static final int PORT = 17891;
    static final int FLAG_DONT_SUPPRESS = 1;
    static final int FLAG_RETRIEVE_WINDOWS = 64;
    static final int FLAG_REPORT_IDS = 16;
    static final int FLAG_NOT_IMPORTANT = 2;

    static UiAutomation automation;
    static Context shellContext;
    static volatile long lastEventAt = 0L;
    static volatile long eventCount = 0L;
    static final ConcurrentHashMap<Integer, Long> relevantEventAt = new ConcurrentHashMap<>();
    static volatile long relevantEventSeq = 0L;
    static final int RELEVANT_EVENT_MASK = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        | AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
        | AccessibilityEvent.TYPE_VIEW_SCROLLED
        | AccessibilityEvent.TYPE_VIEW_FOCUSED
        | AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED
        | AccessibilityEvent.TYPE_WINDOWS_CHANGED;
    static volatile boolean running = true;
    static volatile long lastActivityAt = android.os.SystemClock.uptimeMillis();
    static volatile boolean handlingRequest = false;
    static volatile long daemonIdleTimeoutMs = 120000L;
    static volatile ServerSocket daemonServerSocket = null;
    static final Object idleLock = new Object();
    static volatile String authToken = "";
    static final String TOKEN_FILE = "/data/local/tmp/andcli/token";
    static long snapshotSeq = 0;
    static final LinkedHashMap<String, Elem> refs = new LinkedHashMap<>();
    static int screenW = 1080, screenH = 2400;

    static class VDisplay {
        int id, width, height, dpi;
        VirtualDisplay vd;
        ImageReader reader;
        Surface surface;
        volatile long lastFrameAt = 0;
        volatile int frameCount = 0;
        volatile Bitmap latest;
        int[] pixelBuf;
        byte[] rowBuf;
        long lastConvertAt = 0;
        volatile long lastUsedAt = 0;
        long idleTimeoutMs = 0;
    }
    static final int MAX_VDISPLAYS = 8;
    static final ConcurrentHashMap<Integer, VDisplay> vdisplays = new ConcurrentHashMap<>();
    static DisplayManager displayManager;
    static HandlerThread frameThread;
    static android.os.Handler frameHandler;
    static Object powerService;
    static java.lang.reflect.Method userActivityMethod;
    static java.lang.reflect.Method wakeDisplayMethod;
    static java.lang.reflect.Method isInteractiveMethod;
    static java.lang.reflect.Method isDisplayInteractiveMethod;
    static ScheduledExecutorService awakeExec;
    static android.os.PowerManager.WakeLock keepLock;
    static String keepAwakeMode = "auto";

    static final ConcurrentHashMap<Integer, ScheduledFuture<?>> awakeTasks = new ConcurrentHashMap<>();
    static final ConcurrentHashMap<Integer, Long> displayWokeAt = new ConcurrentHashMap<>();
    static HandlerThread overlayThread;
    static Handler overlayHandler;
    static WindowManager overlayWm;
    static View overlayView;
    static ImageView overlayImage;
    static WindowManager.LayoutParams overlayLp;
    static Runnable overlayTick;
    static int overlayDisplay = -1;
    static volatile boolean overlayShown = false;
    static volatile int overlayTicks = 0;
    static volatile boolean overlayHasFrame = false;
    static volatile int overlayOpacity = 0;
    static volatile String lastOverlayClose = "";
    static Bitmap overlayThumb;
    static Canvas overlayThumbCanvas;
    static final Paint overlayThumbPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    static volatile String overlayCloseAction = "hide";
    static final ConcurrentHashMap<Integer, String> displayPkg = new ConcurrentHashMap<>();

    static class Elem {
        String ref, role, label, desc, rid, cls, hint;
        int x1, y1, x2, y2;
        boolean clickable, longClickable, editable, scrollable, checkable, checked, focused, enabled, secret;
        int display;
        AccessibilityNodeInfo node;
        int centerX() { return (x1 + x2) / 2; }
        int centerY() { return (y1 + y2) / 2; }
    }

    static class TreeResult {
        String json;
        String hash;
        long windowsMs, treeMs, serializeMs, totalMs;
        int nodeCount, elemCount;
        boolean truncated;
        boolean hasApp;
        List<String> texts;
    }

    // ---------- reflection setup ----------
    static Context makeShellContext(final Looper looper) throws Exception {
        Class<?> at = Class.forName("android.app.ActivityThread");
        Object thread = at.getMethod("currentActivityThread").invoke(null);
        if (thread == null) {
            Constructor<?> c = at.getDeclaredConstructor(); c.setAccessible(true);
            thread = c.newInstance();
            java.lang.reflect.Field f = at.getDeclaredField("sCurrentActivityThread"); f.setAccessible(true); f.set(null, thread);
            try { java.lang.reflect.Field m = at.getDeclaredField("mSystemThread"); m.setAccessible(true); m.setBoolean(thread, true); } catch (Throwable ignored) {}
        }
        Method gsc = at.getDeclaredMethod("getSystemContext"); gsc.setAccessible(true);
        final Context system = (Context) gsc.invoke(thread);
        return new ContextWrapper(system) {
            @Override public String getPackageName() { return "com.android.shell"; }
            @Override public String getOpPackageName() { return "com.android.shell"; }
            @Override public Context getApplicationContext() { return this; }
            @Override public Looper getMainLooper() { return looper; }
            @Override public AttributionSource getAttributionSource() {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    return new AttributionSource.Builder(2000).setPackageName("com.android.shell").build();
                }
                return super.getAttributionSource();
            }
        };
    }

    static void setupAutomation() throws Exception {
        if (Looper.getMainLooper() == null) Looper.prepareMainLooper();
        HandlerThread ht = new HandlerThread("andcli-ui");
        ht.start();
        Looper uiLooper = ht.getLooper();
        Object conn = Class.forName("android.app.UiAutomationConnection").getConstructor().newInstance();
        Class<?> iface = Class.forName("android.app.IUiAutomationConnection");
        UiAutomation a = null;
        try {
            Constructor<UiAutomation> c = UiAutomation.class.getConstructor(Looper.class, iface);
            a = c.newInstance(uiLooper, conn);
        } catch (NoSuchMethodException e) {
            shellContext = makeShellContext(uiLooper);
            Constructor<UiAutomation> c = UiAutomation.class.getConstructor(Context.class, iface);
            a = c.newInstance(shellContext, conn);
        }
        if (shellContext == null) {
            try { shellContext = makeShellContext(uiLooper); } catch (Throwable ignored) {}
        }
        Method connect = UiAutomation.class.getMethod("connect", int.class);
        connect.invoke(a, FLAG_DONT_SUPPRESS);
        AccessibilityServiceInfo info = a.getServiceInfo();
        if (info != null) {
            info.flags |= FLAG_RETRIEVE_WINDOWS | FLAG_REPORT_IDS | FLAG_NOT_IMPORTANT;
            a.setServiceInfo(info);
        }
        a.setOnAccessibilityEventListener(new UiAutomation.OnAccessibilityEventListener() {
            @Override public void onAccessibilityEvent(AccessibilityEvent event) {
                long now = SystemClock.uptimeMillis();
                lastEventAt = now;
                eventCount++;
                int type = event.getEventType();
                if ((type & RELEVANT_EVENT_MASK) != 0) {
                    String pkg = event.getPackageName() == null ? "" : event.getPackageName().toString();
                    if (!"com.android.systemui".equals(pkg)) {
                        int d = 0;
                        try { if (Build.VERSION.SDK_INT >= 33) d = event.getDisplayId(); } catch (Throwable ignored) {}
                        if (d < 0) d = 0;
                        relevantEventAt.put(d, now);
                        relevantEventSeq++;
                    }
                }
            }
        });
        automation = a;
        try { dm(); } catch (Throwable ignored) {}
        initPower();
        // screen size: physical size from wm size, fallback to resources
        try {
            String ws = execShell("wm size");
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("Physical size: (\\d+)x(\\d+)").matcher(ws);
            if (m.find()) { screenW = Integer.parseInt(m.group(1)); screenH = Integer.parseInt(m.group(2)); }
            else {
                android.util.DisplayMetrics dm = systemResources();
                if (dm != null) { screenW = dm.widthPixels; screenH = dm.heightPixels; }
            }
        } catch (Throwable ignored) {}
    }

    static android.util.DisplayMetrics systemResources() {
        try {
            Class<?> r = Class.forName("android.content.res.Resources");
            Object sys = r.getMethod("getSystem").invoke(null);
            return (android.util.DisplayMetrics) r.getMethod("getDisplayMetrics").invoke(sys);
        } catch (Throwable t) { return null; }
    }

    // ---------- JSON helpers ----------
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
    static String q(String s) { return "\"" + esc(s) + "\""; }
    static String jbool(boolean b) { return b ? "true" : "false"; }

    // ---------- tree reading ----------
    static String roleOf(AccessibilityNodeInfo n) {
        String cls = n.getClassName() == null ? "" : n.getClassName().toString();
        String simple = cls.substring(cls.lastIndexOf('.') + 1);
        if (n.isEditable()) return "input";
        if (cls.contains("EditText")) return "input";
        if (cls.contains("Button") || simple.equals("ImageButton")) return "button";
        if (cls.contains("CheckBox") || cls.contains("Switch") || cls.contains("ToggleButton")) return "toggle";
        if (cls.contains("RadioButton")) return "radio";
        if (cls.contains("ImageView") || cls.contains("ImageButton")) return "image";
        if (cls.contains("TextView")) return "text";
        if (cls.contains("RecyclerView") || cls.contains("ListView") || cls.contains("ScrollView")) return "list";
        if (cls.contains("WebView")) return "web";
        if (n.isScrollable()) return "scroll";
        if (n.isClickable()) return "clickable";
        return simple.isEmpty() ? "node" : simple;
    }

    static String labelOf(AccessibilityNodeInfo n) {
        CharSequence t = n.getText();
        CharSequence d = n.getContentDescription();
        String s = t != null && t.length() > 0 ? t.toString() : (d != null ? d.toString() : "");
        return s.trim();
    }

    static boolean isSkippedWindow(int type) {
        return type == AccessibilityWindowInfo.TYPE_INPUT_METHOD
            || type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY
            || type == AccessibilityWindowInfo.TYPE_MAGNIFICATION_OVERLAY
            || type == AccessibilityWindowInfo.TYPE_SPLIT_SCREEN_DIVIDER;
    }

    static String windowTypeName(int t) {
        switch (t) {
            case AccessibilityWindowInfo.TYPE_APPLICATION: return "application";
            case AccessibilityWindowInfo.TYPE_SYSTEM: return "system";
            case AccessibilityWindowInfo.TYPE_INPUT_METHOD: return "ime";
            case AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY: return "a11y_overlay";
            case AccessibilityWindowInfo.TYPE_MAGNIFICATION_OVERLAY: return "magnification";
            case AccessibilityWindowInfo.TYPE_SPLIT_SCREEN_DIVIDER: return "split_divider";
            default: return "other";
        }
    }

    static class Builder {
        final StringBuilder sb = new StringBuilder(8192);
        final List<Elem> elems = new ArrayList<>();
        final HashMap<String, Elem> map = new HashMap<>();
        final java.util.HashSet<String> seen = new java.util.HashSet<>();
        long hash = 0xcbf29ce484222325L;
        boolean includeInHash = true;
        int nodeCount = 0;
        boolean truncated = false;
        final int maxElems;
        int displayId = 0;
        int maxDepth = 80;
        String filter = null;
        Builder(int maxElems) { this.maxElems = maxElems; }

        void mix(String s) {
            if (!includeInHash) return;
            if (s == null) return;
            for (int i = 0; i < s.length(); i++) { hash ^= s.charAt(i); hash *= 0x100000001b3L; }
        }
        void mixInt(int v) { if (!includeInHash) return; hash ^= v; hash *= 0x100000001b3L; }

        void visit(AccessibilityNodeInfo n, int depth, List<String> texts, boolean[] hasApp) {
            if (n == null || depth > maxDepth || nodeCount > 6000) { truncated = true; return; }
            nodeCount++;
            boolean visible = n.isVisibleToUser();
            if (!visible) return;
            Rect r = new Rect();
            n.getBoundsInScreen(r);
            String label = labelOf(n);
            String cls = n.getClassName() == null ? "" : n.getClassName().toString();
            String rid = n.getViewIdResourceName();
            boolean editable = n.isEditable();
            boolean clickable = n.isClickable();
            boolean longClickable = n.isLongClickable();
            boolean scrollable = n.isScrollable();
            boolean checkable = n.isCheckable();
            boolean checked = n.isChecked();
            boolean focused = n.isFocused();
            boolean enabled = n.isEnabled();
            boolean secret = n.isPassword();

            mix(cls); mix(label); mix(rid); mixInt(r.left); mixInt(r.top); mixInt(r.right); mixInt(r.bottom);
            mixInt((clickable?1:0)|(editable?2:0)|(scrollable?4:0)|(focused?8:0)|(checked?16:0)|(enabled?32:0));
            if (label.length() > 0 && texts != null && texts.size() < 600) texts.add(label);

            boolean interactive = clickable || longClickable || editable || scrollable;
            if (r.width() >= 5 && r.height() >= 5 && (label.length() > 0 || interactive)) {
                String role = roleOf(n);
                boolean pass = filter == null || filter.isEmpty();
                if (!pass) {
                    String hay = (label + " " + (rid == null ? "" : rid) + " " + cls).toLowerCase();
                    pass = hay.contains(filter);
                }
                String key = role + "|" + label + "|" + r.left + "," + r.top + "," + r.right + "," + r.bottom;
                if (pass && seen.add(key) && elems.size() < maxElems) {
                    Elem e = new Elem();
                    e.ref = "@e" + (elems.size() + 1);
                    e.role = role; e.label = label; e.desc = n.getContentDescription() == null ? "" : n.getContentDescription().toString();
                    e.rid = rid == null ? "" : rid; e.cls = cls;
                    try { CharSequence h = n.getHintText(); e.hint = h == null ? "" : h.toString(); } catch (Throwable t) { e.hint = ""; }
                    e.x1 = r.left; e.y1 = r.top; e.x2 = r.right; e.y2 = r.bottom;
                    e.clickable = clickable; e.longClickable = longClickable; e.editable = editable; e.scrollable = scrollable;
                    e.checkable = checkable; e.checked = checked; e.focused = focused; e.enabled = enabled; e.secret = secret;
                    e.display = displayId;
                    e.node = n;
                    elems.add(e); map.put(e.ref, e);
                }
            }
            int cc = n.getChildCount();
            for (int i = 0; i < cc; i++) {
                AccessibilityNodeInfo ch = null;
                try { ch = n.getChild(i); } catch (Throwable ignored) {}
                if (ch != null) visit(ch, depth + 1, texts, hasApp);
            }
        }

        String elemJson(Elem e) {
            StringBuilder b = new StringBuilder(160);
            b.append("{").append(q("ref")).append(":").append(q(e.ref));
            b.append(",").append(q("role")).append(":").append(q(e.role));
            b.append(",").append(q("text")).append(":").append(q(e.label));
            if (e.desc.length() > 0 && !e.desc.equals(e.label)) b.append(",").append(q("desc")).append(":").append(q(e.desc));
            if (e.rid.length() > 0) b.append(",").append(q("id")).append(":").append(q(e.rid));
            if (e.hint.length() > 0 && !e.hint.equals(e.label)) b.append(",").append(q("hint")).append(":").append(q(e.hint));
            b.append(",").append(q("bounds")).append(":[").append(e.x1).append(",").append(e.y1).append(",").append(e.x2).append(",").append(e.y2).append("]");
            b.append(",").append(q("center")).append(":[").append(e.centerX()).append(",").append(e.centerY()).append("]");
            if (e.clickable) b.append(",\"clickable\":true");
            if (e.longClickable) b.append(",\"longClickable\":true");
            if (e.editable) b.append(",\"editable\":true");
            if (e.scrollable) b.append(",\"scrollable\":true");
            if (e.checkable) b.append(",\"checked\":").append(jbool(e.checked));
            if (e.focused) b.append(",\"focused\":true");
            if (!e.enabled) b.append(",\"disabled\":true");
            if (e.secret) b.append(",\"secret\":true");
            b.append("}");
            return b.toString();
        }
    }

    static TreeResult readTree(int maxElems, boolean includeTexts, int targetDisplay) {
        return readTree(maxElems, includeTexts, targetDisplay, 80, null);
    }

    static TreeResult readTree(int maxElems, boolean includeTexts, int targetDisplay, int maxDepth, String filter) {
        TreeResult tr = new TreeResult();
        long t0 = SystemClock.uptimeMillis();
        Builder b = new Builder(maxElems);
        b.displayId = targetDisplay;
        b.maxDepth = maxDepth > 0 ? maxDepth : 80;
        b.filter = filter == null || filter.isEmpty() ? null : filter.toLowerCase();
        List<String> texts = includeTexts ? new ArrayList<String>() : null;
        StringBuilder windowsJson = new StringBuilder();
        String focusPkg = "", focusTitle = "", focusClass = "";
        boolean hasApp = false;
        int displayCount = 0;
        try {
            SparseArray<List<AccessibilityWindowInfo>> all = automation.getWindowsOnAllDisplays();
            long t1 = SystemClock.uptimeMillis();
            tr.windowsMs = t1 - t0;
            List<Object[]> flat = new ArrayList<>();
            for (int di = 0; di < all.size(); di++) {
                int displayId = all.keyAt(di);
                if (displayId != targetDisplay) continue;
                List<AccessibilityWindowInfo> ws = all.valueAt(di);
                if (ws == null) continue;
                displayCount++;
                for (AccessibilityWindowInfo w : ws) flat.add(new Object[]{displayId, w});
            }
            // topmost app first: sort by focused/active then layer desc
            flat.sort((a, b2) -> {
                AccessibilityWindowInfo wa = (AccessibilityWindowInfo) a[1], wb = (AccessibilityWindowInfo) b2[1];
                int fa = (wa.isFocused() ? 2 : 0) + (wa.isActive() ? 1 : 0);
                int fb = (wb.isFocused() ? 2 : 0) + (wb.isActive() ? 1 : 0);
                if (fa != fb) return fb - fa;
                return Integer.compare(wb.getLayer(), wa.getLayer());
            });
            windowsJson.append("[");
            boolean firstW = true;
            for (Object[] pair : flat) {
                int displayId = (Integer) pair[0];
                AccessibilityWindowInfo w = (AccessibilityWindowInfo) pair[1];
                int type = w.getType();
                if (isSkippedWindow(type)) continue;
                Rect wr = new Rect(); w.getBoundsInScreen(wr);
                CharSequence title = w.getTitle();
                String titleS = title == null ? "" : title.toString();
                AccessibilityNodeInfo root = null;
                try { root = w.getRoot(); } catch (Throwable ignored) {}
                String pkg = (root != null && root.getPackageName() != null) ? root.getPackageName().toString() : "";
                if (!firstW) windowsJson.append(",");
                firstW = false;
                windowsJson.append("{\"display\":").append(displayId)
                    .append(",\"type\":").append(q(windowTypeName(type)))
                    .append(",\"layer\":").append(w.getLayer())
                    .append(",\"id\":").append(w.getId())
                    .append(",\"pkg\":").append(q(pkg))
                    .append(",\"title\":").append(q(titleS))
                    .append(",\"active\":").append(jbool(w.isActive()))
                    .append(",\"focused\":").append(jbool(w.isFocused()))
                    .append(",\"bounds\":[").append(wr.left).append(",").append(wr.top).append(",").append(wr.right).append(",").append(wr.bottom).append("]}");
                if (type == AccessibilityWindowInfo.TYPE_APPLICATION) hasApp = true;
                b.includeInHash = (type == AccessibilityWindowInfo.TYPE_APPLICATION);
                boolean isTopApp = focusPkg.isEmpty() && type == AccessibilityWindowInfo.TYPE_APPLICATION && pkg.length() > 0;
                if (isTopApp) { focusPkg = pkg; focusTitle = titleS; }
                if (root != null) {
                    if (isTopApp && focusClass.isEmpty()) {
                        focusClass = root.getClassName() == null ? "" : root.getClassName().toString();
                    }
                    b.visit(root, 0, texts, null);
                }
            }
            windowsJson.append("]");
            if (targetDisplay != 0 && focusPkg.length() > 0) displayPkg.put(targetDisplay, focusPkg);
            long t2 = SystemClock.uptimeMillis();
            tr.treeMs = t2 - t1;
            // build JSON
            StringBuilder sb = new StringBuilder(16384);
            sb.append("{\"ok\":true,\"cmd\":\"observe\",\"snapshot\":").append(snapshotSeq + 1);
            sb.append(",\"ts\":").append(System.currentTimeMillis());
            int sw = screenW, sh = screenH;
            if (targetDisplay != 0 && vdisplays.containsKey(targetDisplay)) {
                VDisplay vd = vdisplays.get(targetDisplay);
                if (vd != null) { sw = vd.width; sh = vd.height; }
            }
            sb.append(",\"display\":").append(targetDisplay).append(",\"screen\":{\"width\":").append(sw).append(",\"height\":").append(sh).append("}");
            sb.append(",\"focus\":{\"pkg\":").append(q(focusPkg)).append(",\"title\":").append(q(focusTitle)).append(",\"class\":").append(q(focusClass)).append("}");
            sb.append(",\"hash\":").append(q(Long.toHexString(b.hash)));
            sb.append(",\"windows\":").append(windowsJson);
            sb.append(",\"elements\":[");
            for (int i = 0; i < b.elems.size(); i++) {
                if (i > 0) sb.append(",");
                sb.append(b.elemJson(b.elems.get(i)));
            }
            sb.append("]");
            if (texts != null) {
                sb.append(",\"texts\":[");
                for (int i = 0; i < texts.size(); i++) { if (i > 0) sb.append(","); sb.append(q(texts.get(i))); }
                sb.append("]");
            }
            sb.append(",\"nodeCount\":").append(b.nodeCount).append(",\"elementCount\":").append(b.elems.size());
            sb.append(",\"truncated\":").append(jbool(b.truncated));
            long t3 = SystemClock.uptimeMillis();
            tr.serializeMs = t3 - t2;
            tr.totalMs = t3 - t0;
            tr.nodeCount = b.nodeCount; tr.elemCount = b.elems.size(); tr.truncated = b.truncated;
            tr.hasApp = hasApp;
            tr.texts = texts;
            tr.hash = Long.toHexString(b.hash);
            // timings appended before final }
            sb.append(",\"timing\":{\"total_ms\":").append(tr.totalMs)
              .append(",\"windows_ms\":").append(tr.windowsMs)
              .append(",\"tree_ms\":").append(tr.treeMs)
              .append(",\"serialize_ms\":").append(tr.serializeMs).append("}}");
            tr.json = sb.toString();
            // commit refs
            snapshotSeq++;
            refs.clear();
            refs.putAll(b.map);
        } catch (Throwable t) {
            tr.json = "{\"ok\":false,\"error\":" + q("read failed: " + t) + "}";
            tr.hash = "";
        }
        return tr;
    }

    // ---------- actions ----------
    static void sleep(long ms) { try { Thread.sleep(ms); } catch (InterruptedException ignored) {} }

    static java.lang.reflect.Method inputManagerInject;
    static Object inputManagerInstance;

    static boolean setEventDisplay(InputEvent ev, int displayId) {
        if (displayId == 0) return true;
        try {
            java.lang.reflect.Method m = null;
            try { m = ev.getClass().getMethod("setDisplayId", int.class); } catch (NoSuchMethodException e) {
                m = InputEvent.class.getMethod("setDisplayId", int.class);
            }
            m.invoke(ev, displayId);
            return true;
        } catch (Throwable t) { return false; }
    }

    static Object inputManager() {
        if (inputManagerInstance != null) return inputManagerInstance;
        try {
            Class<?> c = Class.forName("android.hardware.input.InputManagerGlobal");
            inputManagerInstance = c.getMethod("getInstance").invoke(null);
        } catch (Throwable t) {
            try {
                Class<?> c = Class.forName("android.hardware.input.InputManager");
                inputManagerInstance = c.getMethod("getInstance").invoke(null);
            } catch (Throwable t2) { return null; }
        }
        return inputManagerInstance;
    }

    /** mode: 0=async, 1=wait_for_result, 2=wait_for_finish */
    static boolean inject(InputEvent ev, int displayId, int mode) {
        if (displayId == 0) {
            try { return automation.injectInputEvent(ev, mode == 2); }
            catch (Throwable t) { return false; }
        }
        try {
            if (!setEventDisplay(ev, displayId)) return false;
            Object im = inputManager();
            if (im == null) return false;
            if (inputManagerInject == null) {
                inputManagerInject = im.getClass().getMethod("injectInputEvent", InputEvent.class, int.class);
            }
            Object r = inputManagerInject.invoke(im, ev, mode);
            return r instanceof Boolean && (Boolean) r;
        } catch (Throwable t) { return false; }
    }

    static long tapAt(int x, int y, int holdMs, int displayId) {
        long t0 = SystemClock.uptimeMillis();
        long down = SystemClock.uptimeMillis();
        MotionEvent e1 = MotionEvent.obtain(down, down, MotionEvent.ACTION_DOWN, x, y, 0);
        boolean ok = inject(e1, displayId, 2); e1.recycle();
        if (holdMs > 0) sleep(holdMs);
        long up = SystemClock.uptimeMillis();
        MotionEvent e2 = MotionEvent.obtain(down, up, MotionEvent.ACTION_UP, x, y, 0);
        ok = inject(e2, displayId, 2) && ok; e2.recycle();
        return ok ? SystemClock.uptimeMillis() - t0 : -1;
    }

    static long swipeAt(int x1, int y1, int x2, int y2, int durationMs, int displayId) {
        long t0 = SystemClock.uptimeMillis();
        long down = t0;
        MotionEvent d = MotionEvent.obtain(down, down, MotionEvent.ACTION_DOWN, x1, y1, 0);
        boolean ok = inject(d, displayId, 2); d.recycle();
        int steps = Math.max(2, durationMs / 16);
        for (int i = 1; i <= steps; i++) {
            float f = i / (float) steps;
            int x = Math.round(x1 + (x2 - x1) * f);
            int y = Math.round(y1 + (y2 - y1) * f);
            long now = SystemClock.uptimeMillis();
            long target = down + (long) (durationMs * f);
            if (target > now) sleep(target - now);
            MotionEvent m = MotionEvent.obtain(down, SystemClock.uptimeMillis(), MotionEvent.ACTION_MOVE, x, y, 0);
            inject(m, displayId, 0); m.recycle();
        }
        long up = Math.max(SystemClock.uptimeMillis(), down + durationMs);
        MotionEvent u = MotionEvent.obtain(down, up, MotionEvent.ACTION_UP, x2, y2, 0);
        ok = inject(u, displayId, 2) && ok; u.recycle();
        return ok ? SystemClock.uptimeMillis() - t0 : -1;
    }

    static boolean injectKeyCode(int code, int displayId) {
        long t = SystemClock.uptimeMillis();
        KeyEvent d = new KeyEvent(t, t, KeyEvent.ACTION_DOWN, code, 0);
        boolean ok = inject(d, displayId, 2);
        KeyEvent u = new KeyEvent(t, SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, code, 0);
        ok = inject(u, displayId, 2) && ok;
        return ok;
    }

    static boolean injectAscii(String text, int displayId) {
        KeyCharacterMap map = KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD);
        char[] chars = text.toCharArray();
        KeyEvent[] evs = map.getEvents(chars);
        if (evs == null) return false;
        boolean ok = true;
        for (KeyEvent e : evs) {
            ok = inject(e, displayId, 2) && ok;
        }
        return ok;
    }

    static AccessibilityNodeInfo findFocusedEditable(int targetDisplay) {
        try {
            SparseArray<List<AccessibilityWindowInfo>> all = automation.getWindowsOnAllDisplays();
            for (int di = 0; di < all.size(); di++) {
                int displayId = all.keyAt(di);
                if (displayId != targetDisplay) continue;
                List<AccessibilityWindowInfo> ws = all.valueAt(di);
                if (ws == null) continue;
                for (AccessibilityWindowInfo w : ws) {
                    if (isSkippedWindow(w.getType())) continue;
                    AccessibilityNodeInfo root = null;
                    try { root = w.getRoot(); } catch (Throwable ignored) {}
                    AccessibilityNodeInfo found = findFocused(root, 0);
                    if (found != null) return found;
                }
            }
        } catch (Throwable ignored) {}
        return null;
    }

    static AccessibilityNodeInfo findFocused(AccessibilityNodeInfo n, int depth) {
        if (n == null || depth > 80) return null;
        try {
            if (n.isVisibleToUser() && n.isFocused() && (n.isEditable() || (n.getClassName() != null && n.getClassName().toString().contains("EditText")))) return n;
            for (int i = 0; i < n.getChildCount(); i++) {
                AccessibilityNodeInfo c = null;
                try { c = n.getChild(i); } catch (Throwable ignored) {}
                AccessibilityNodeInfo r = findFocused(c, depth + 1);
                if (r != null) return r;
            }
        } catch (Throwable ignored) {}
        return null;
    }

    static boolean setText(AccessibilityNodeInfo node, String text) {
        if (node == null) return false;
        try {
            Bundle b = new Bundle();
            b.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text);
            return node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, b);
        } catch (Throwable t) { return false; }
    }




    // ---------- optional system keep-awake (partial wake lock) ----------
    static void updateKeepLock() {
        try {
            if (shellContext == null) shellContext = makeShellContext(Looper.getMainLooper());
            android.os.PowerManager pm = (android.os.PowerManager) shellContext.getSystemService(Context.POWER_SERVICE);
            if (pm == null) return;
            boolean want = "on".equals(keepAwakeMode) || ("auto".equals(keepAwakeMode) && !vdisplays.isEmpty());
            if (want) {
                if (keepLock == null) {
                    keepLock = pm.newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "andcli:keep");
                    keepLock.setReferenceCounted(false);
                }
                if (!keepLock.isHeld()) keepLock.acquire();
            } else {
                if (keepLock != null && keepLock.isHeld()) keepLock.release();
            }
        } catch (Throwable ignored) {}
    }

    static String keepAwakeCmd(String action) {
        try {
            if (action == null) action = "status";
            if ("on".equals(action) || "off".equals(action) || "auto".equals(action)) {
                keepAwakeMode = action;
                updateKeepLock();
            }
            boolean held = keepLock != null && keepLock.isHeld();
            return "{\"ok\":true,\"cmd\":\"keepawake\",\"mode\":\"" + keepAwakeMode + "\",\"held\":" + jbool(held)
                + ",\"vdisplays\":" + vdisplays.size() + "}";
        } catch (Throwable t) {
            return err("keepawake_failed", String.valueOf(t));
        }
    }

    // ---------- display keep-awake (borrowed from Mika DisplayAwake/DisplayWake) ----------
    static void initPower() {
        try {
            Object binder = Class.forName("android.os.ServiceManager").getMethod("getService", String.class).invoke(null, "power");
            powerService = Class.forName("android.os.IPowerManager$Stub").getMethod("asInterface", android.os.IBinder.class).invoke(null, binder);
            for (java.lang.reflect.Method m : powerService.getClass().getMethods()) {
                String n = m.getName();
                if (n.equals("userActivity") && m.getParameterTypes().length == 4
                        && m.getParameterTypes()[0] == int.class && m.getParameterTypes()[1] == long.class) {
                    userActivityMethod = m;
                } else if (n.equals("wakeUpWithDisplayId") && m.getParameterTypes().length == 5) {
                    wakeDisplayMethod = m;
                } else if (n.equals("isInteractive") && m.getParameterTypes().length == 0) {
                    isInteractiveMethod = m;
                } else if (n.equals("isDisplayInteractive") && m.getParameterTypes().length == 1
                        && m.getParameterTypes()[0] == int.class) {
                    isDisplayInteractiveMethod = m;
                }
            }
        } catch (Throwable t) { /* keep-awake unavailable */ }
    }

    static boolean mainInteractive() {
        try {
            if (powerService != null && isInteractiveMethod != null) {
                Object r = isInteractiveMethod.invoke(powerService);
                if (r instanceof Boolean) return (Boolean) r;
            }
        } catch (Throwable ignored) {}
        return true;
    }

    static void pokeDisplay(int displayId) {
        if (powerService == null || userActivityMethod == null) return;
        try {
            userActivityMethod.invoke(powerService, displayId, SystemClock.uptimeMillis(), 2, 0);
        } catch (Throwable ignored) {}
    }

    static boolean wakeDisplayGroup(int displayId) {
        if (powerService == null || wakeDisplayMethod == null) return false;
        try {
            wakeDisplayMethod.invoke(powerService, SystemClock.uptimeMillis(), 2, "andcli:wake", "com.android.shell", displayId);
            return true;
        } catch (Throwable t) { return false; }
    }

    static void startDisplayAwake(final int displayId) {
        if (awakeExec == null) {
            awakeExec = Executors.newSingleThreadScheduledExecutor(new java.util.concurrent.ThreadFactory() {
                @Override public Thread newThread(Runnable r) {
                    Thread t = new Thread(r, "andcli-display-awake");
                    t.setDaemon(true);
                    return t;
                }
            });
        }
        ScheduledFuture<?> f = awakeExec.scheduleAtFixedRate(new Runnable() {
            @Override public void run() {
                try {
                    if (!vdisplays.containsKey(displayId)) return;
                    if (!displayInteractive(displayId)) wakeDisplayGroup(displayId);
                    pokeDisplay(displayId);
                } catch (Throwable ignored) {}
            }
        }, 0, 4000, TimeUnit.MILLISECONDS);
        awakeTasks.put(displayId, f);
        ensureIdleReaper();
    }

    static volatile ScheduledFuture<?> idleReaperTask;
    static void ensureIdleReaper() {
        if (idleReaperTask != null || awakeExec == null) return;
        idleReaperTask = awakeExec.scheduleAtFixedRate(new Runnable() {
            @Override public void run() {
                try {
                    long now = SystemClock.uptimeMillis();
                    for (VDisplay v : vdisplays.values()) {
                        if (v.idleTimeoutMs > 0 && v.lastUsedAt > 0 && now - v.lastUsedAt > v.idleTimeoutMs) {
                            destroyVDisplay(v.id);
                        }
                    }
                } catch (Throwable ignored) {}
            }
        }, 10, 10, TimeUnit.SECONDS);
    }

    static void stopDisplayAwake(int displayId) {
        ScheduledFuture<?> f = awakeTasks.remove(displayId);
        if (f != null) f.cancel(false);
        displayWokeAt.remove(displayId);
    }

    static boolean displayInteractive(int displayId) {
        try {
            if (powerService != null && isDisplayInteractiveMethod != null) {
                Object r = isDisplayInteractiveMethod.invoke(powerService, displayId);
                if (r instanceof Boolean) return (Boolean) r;
            }
        } catch (Throwable ignored) {}
        return mainInteractive();
    }

    /** Call before injecting input / launching onto a virtual display. Returns false if the display is still not interactive. */
    static boolean beforeDisplayUse(int displayId) {
        if (displayId <= 0 || !vdisplays.containsKey(displayId)) return true;
        if (displayInteractive(displayId)) { displayWokeAt.remove(displayId); return true; }
        Long at = displayWokeAt.get(displayId);
        if (at == null) {
            if (wakeDisplayGroup(displayId)) {
                displayWokeAt.put(displayId, SystemClock.uptimeMillis());
                at = displayWokeAt.get(displayId);
            }
        }
        long deadline = SystemClock.uptimeMillis() + 500;
        while (SystemClock.uptimeMillis() < deadline) {
            if (displayInteractive(displayId)) return true;
            sleep(50);
        }
        return displayInteractive(displayId);
    }

    static void touchDisplay(int displayId) {
        if (displayId <= 0) return;
        VDisplay v = vdisplays.get(displayId);
        if (v != null) v.lastUsedAt = SystemClock.uptimeMillis();
    }

    static String powerInfo() {
        StringBuilder sb = new StringBuilder("{\"ok\":true,\"cmd\":\"power_info\",\"userActivity\":")
            .append(userActivityMethod != null).append(",\"wakeUpWithDisplayId\":").append(wakeDisplayMethod != null)
            .append(",\"isInteractive\":").append(mainInteractive())
            .append(",\"methods\":[");
        boolean first = true;
        if (powerService != null) {
            for (java.lang.reflect.Method m : powerService.getClass().getMethods()) {
                String n = m.getName();
                if (n.toLowerCase().contains("wake") || n.toLowerCase().contains("useractivity") || n.toLowerCase().contains("interactive")) {
                    if (!first) sb.append(",");
                    first = false;
                    sb.append(q(n + "/" + m.getParameterTypes().length));
                }
            }
        }
        sb.append("]}");
        return sb.toString();
    }

    // ---------- virtual display ----------
    static DisplayManager dm() {
        if (displayManager != null) return displayManager;
        try {
            if (shellContext == null) shellContext = makeShellContext(Looper.getMainLooper());
            // Must bind DisplayManager to our shell context (package com.android.shell / uid 2000).
            // getSystemService would bind it to the system context, whose package doesn't match uid 2000.
            try {
                java.lang.reflect.Constructor<DisplayManager> c = DisplayManager.class.getDeclaredConstructor(Context.class);
                c.setAccessible(true);
                displayManager = c.newInstance(shellContext);
            } catch (Throwable t) {
                Object o = shellContext.getSystemService(Context.DISPLAY_SERVICE);
                if (o instanceof DisplayManager) displayManager = (DisplayManager) o;
            }
        } catch (Throwable ignored) {}
        return displayManager;
    }

    static int virtualDisplayFlags(boolean trusted) {
        int sdk = Build.VERSION.SDK_INT;
        int flags = (1 << 0) | (1 << 3) | (1 << 6) | (1 << 7) | (1 << 8);
        if (sdk >= 33) {
            flags |= (1 << 13);
            if (trusted) flags |= (1 << 10) | (1 << 11) | (1 << 12);
        }
        if (sdk >= 34 && trusted) flags |= (1 << 14) | (1 << 16);
        return flags;
    }

    static void setFullscreenWindowingMode(int displayId) {
        try {
            Object wm = Class.forName("android.view.WindowManagerGlobal").getMethod("getWindowManagerService").invoke(null);
            wm.getClass().getMethod("setWindowingMode", int.class, int.class).invoke(wm, displayId, 1);
        } catch (Throwable t) {
            execShell("wm set-display-windowing-mode -d " + displayId + " 1");
        }
    }

    static void setImePolicy(int displayId) {
        try {
            Object wm = Class.forName("android.view.WindowManagerGlobal").getMethod("getWindowManagerService").invoke(null);
            wm.getClass().getMethod("setDisplayImePolicy", int.class, int.class).invoke(wm, displayId, 0);
        } catch (Throwable ignored) {}
    }

    /** Fill v.latest in place (reusing Bitmap + int[] buffers). Caller holds synchronized(v). */
    static void fillBitmap(Image image, VDisplay v) {
        int w = image.getWidth(), h = image.getHeight();
        Image.Plane plane = image.getPlanes()[0];
        java.nio.ByteBuffer buf = plane.getBuffer();
        int rowStride = plane.getRowStride();
        int pixelStride = plane.getPixelStride();
        if (v.latest == null || v.latest.isRecycled() || v.latest.getWidth() != w || v.latest.getHeight() != h) {
            if (v.latest != null && !v.latest.isRecycled()) v.latest.recycle();
            v.latest = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            v.pixelBuf = new int[w * h];
        }
        if (v.rowBuf == null || v.rowBuf.length < rowStride) v.rowBuf = new byte[rowStride];
        int[] pixels = v.pixelBuf;
        byte[] row = v.rowBuf;
        for (int y = 0; y < h; y++) {
            buf.position(y * rowStride);
            int n = Math.min(rowStride, buf.remaining());
            buf.get(row, 0, n);
            int off = 0, base = y * w;
            for (int x = 0; x < w; x++) {
                int r = row[off] & 0xff, g = row[off + 1] & 0xff, b = row[off + 2] & 0xff, a = row[off + 3] & 0xff;
                pixels[base + x] = (a << 24) | (r << 16) | (g << 8) | b;
                off += pixelStride;
            }
        }
        v.latest.setPixels(pixels, 0, w, 0, 0, w, h);
    }

    static String createVDisplay(int w, int h, int dpi, long idleTimeoutMs) {
        long t0 = SystemClock.uptimeMillis();
        if (vdisplays.size() >= MAX_VDISPLAYS) {
            return err("too_many_displays", "limit " + MAX_VDISPLAYS + " virtual displays; destroy one first");
        }
        DisplayManager manager = dm();
        if (manager == null) return err("no_display_manager", "cannot get DisplayManager from shell context");
        ImageReader reader = null;
        Surface surface = null;
        VirtualDisplay vd = null;
        Throwable last = null;
        try {
            reader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2);
            surface = reader.getSurface();
            for (boolean trusted : new boolean[]{true, false}) {
                try {
                    int flags = virtualDisplayFlags(trusted);
                    vd = manager.createVirtualDisplay("andcli-agent", w, h, dpi, surface, flags);
                    if (vd != null) break;
                } catch (Throwable t) { last = t; t.printStackTrace(); }
            }
        } catch (Throwable t) { last = t; t.printStackTrace(); }
        if (vd == null) {
            try { if (reader != null) reader.close(); } catch (Throwable ignored) {}
            return err("create_failed", String.valueOf(last));
        }
        int id = vd.getDisplay().getDisplayId();
        final VDisplay v = new VDisplay();
        v.id = id; v.width = w; v.height = h; v.dpi = dpi; v.vd = vd; v.reader = reader; v.surface = surface;
        v.idleTimeoutMs = Math.max(0, idleTimeoutMs);
        v.lastUsedAt = SystemClock.uptimeMillis();
        if (frameThread == null) {
            frameThread = new HandlerThread("andcli-frames");
            frameThread.start();
            frameHandler = new android.os.Handler(frameThread.getLooper());
        }
        reader.setOnImageAvailableListener(new ImageReader.OnImageAvailableListener() {
            @Override public void onImageAvailable(ImageReader r) {
                v.frameCount++;
                v.lastFrameAt = SystemClock.uptimeMillis();
                long now = v.lastFrameAt;
                Image img = null;
                try {
                    img = r.acquireLatestImage();
                    if (img != null) {
                        long interval = (overlayShown && overlayDisplay == v.id) ? 200 : 800;
                        if (now - v.lastConvertAt >= interval) {
                            synchronized (v) {
                                fillBitmap(img, v);
                                v.lastConvertAt = now;
                            }
                        }
                    }
                } catch (Throwable ignored) {
                } finally {
                    if (img != null) { try { img.close(); } catch (Throwable ignored) {} }
                }
            }
        }, frameHandler);
        vdisplays.put(id, v);
        setFullscreenWindowingMode(id);
        setImePolicy(id);
        startDisplayAwake(id);
        updateKeepLock();
        return "{\"ok\":true,\"cmd\":\"vdisplay_create\",\"display\":" + id
            + ",\"width\":" + w + ",\"height\":" + h + ",\"dpi\":" + dpi
            + ",\"idle_timeout_ms\":" + v.idleTimeoutMs
            + ",\"ms\":" + (SystemClock.uptimeMillis() - t0) + "}";
    }

    static String destroyVDisplay(int id) {
        VDisplay v = vdisplays.remove(id);
        if (v == null) return err("not_found", "no such virtual display: " + id);
        displayPkg.remove(id);
        if (overlayShown && overlayDisplay == id) hideOverlayQuiet();
        stopDisplayAwake(id);
        updateKeepLock();
        try { if (v.reader != null) v.reader.setOnImageAvailableListener(null, null); } catch (Throwable ignored) {}
        try { if (v.vd != null) v.vd.release(); } catch (Throwable ignored) {}
        try { if (v.reader != null) v.reader.close(); } catch (Throwable ignored) {}
        try { if (v.latest != null && !v.latest.isRecycled()) v.latest.recycle(); } catch (Throwable ignored) {}
        return "{\"ok\":true,\"cmd\":\"vdisplay_destroy\",\"display\":" + id + "}";
    }

    static String listVDisplays() {
        StringBuilder sb = new StringBuilder("{\"ok\":true,\"cmd\":\"vdisplay_list\",\"max\":").append(MAX_VDISPLAYS).append(",\"displays\":[");
        List<VDisplay> all = new ArrayList<>(vdisplays.values());
        all.sort((a, b) -> Integer.compare(a.id, b.id));
        boolean first = true;
        long now = SystemClock.uptimeMillis();
        for (VDisplay v : all) {
            if (!first) sb.append(",");
            first = false;
            sb.append("{\"display\":").append(v.id)
              .append(",\"width\":").append(v.width).append(",\"height\":").append(v.height)
              .append(",\"dpi\":").append(v.dpi)
              .append(",\"frames\":").append(v.frameCount)
              .append(",\"last_frame_age_ms\":").append(v.lastFrameAt == 0 ? -1 : now - v.lastFrameAt)
              .append(",\"idle_ms\":").append(v.lastUsedAt == 0 ? -1 : now - v.lastUsedAt)
              .append(",\"idle_timeout_ms\":").append(v.idleTimeoutMs)
              .append("}");
        }
        sb.append("]}");
        return sb.toString();
    }

    static String destroyAllVDisplays() {
        int n = 0;
        for (Integer id : new ArrayList<>(vdisplays.keySet())) {
            destroyVDisplay(id);
            n++;
        }
        return "{\"ok\":true,\"cmd\":\"vdisplay_destroy_all\",\"destroyed\":" + n + "}";
    }

    static String launchOnDisplay(String pkg, int displayId) {
        if (pkg == null || !pkg.matches("[A-Za-z0-9_.]+")) return err("bad_args", "invalid package name");
        String disabled = execShell("pm list packages -d 2>/dev/null | grep -x 'package:" + pkg + "'");
        if (!disabled.trim().isEmpty()) {
            return err("app_disabled", pkg + " is frozen/disabled; unfreeze it first (e.g. open IceBox)");
        }
        if (displayId == 0) {
            // NOTE: do NOT use `monkey` here. Monkey's finally-block injects a
            // MonkeyRotationEvent(ROTATION_0, persist=false) which calls
            // IWindowManager.thawRotation() -> DisplayRotation.setUserRotation(FREE)
            // -> writes Settings.System.ACCELEROMETER_ROTATION=1, silently turning
            // the user's auto-rotate switch ON after every launch. Use am start instead.
            String resolved = execShell("cmd package resolve-activity --brief " + pkg + " 2>&1");
            String comp = "";
            for (String line : resolved.split("\n")) {
                line = line.trim();
                if (line.contains("/") && !line.startsWith("priority") && !line.contains(" ")) comp = line;
            }
            if (comp.isEmpty()) {
                String inst = execShell("pm list packages 2>/dev/null | grep -x 'package:" + pkg + "'");
                if (inst.trim().isEmpty()) return err("not_installed", pkg + " is not installed");
                return err("launch_failed", pkg + " has no launcher activity");
            }
            String out = execShell("am start -n " + comp + " 2>&1");
            boolean ok = out.contains("Starting:") || out.contains("Status: ok")
                    || out.contains("Warning: Activity not started");
            if (!ok) return err("launch_failed", trim(out, 400));
            return "{\"ok\":true,\"cmd\":\"launch\",\"package\":" + q(pkg) + ",\"display\":0,\"component\":" + q(comp) + ",\"output\":" + q(trim(out, 300)) + "}";
        }
        if (!vdisplays.containsKey(displayId)) return err("not_found", "no such virtual display: " + displayId);
        if (!beforeDisplayUse(displayId)) return err("display_not_interactive", "display " + displayId + " is not interactive");
        String resolved = execShell("cmd package resolve-activity --brief " + pkg + " 2>&1");
        String comp = "";
        for (String line : resolved.split("\n")) {
            line = line.trim();
            if (line.contains("/") && !line.startsWith("priority") && !line.contains(" ")) comp = line;
        }
        if (comp.isEmpty()) {
            String inst = execShell("pm list packages 2>/dev/null | grep -x 'package:" + pkg + "'");
            if (inst.trim().isEmpty()) return err("not_installed", pkg + " is not installed");
            return err("launch_failed", pkg + " has no launcher activity (is it frozen/disabled?)");
        }
        String cmd = "am start --display " + displayId + " -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n " + comp + " 2>&1";
        String out = execShell(cmd);
        boolean ok = out.contains("Starting:") || out.contains("Status: ok") || out.contains("Warning: Activity not started");
        if (!ok) return err("launch_failed", trim(out, 500));
        return "{\"ok\":true,\"cmd\":\"launch\",\"package\":" + q(pkg) + ",\"display\":" + displayId + ",\"component\":" + q(comp) + ",\"output\":" + q(trim(out, 300)) + "}";
    }



    static class OverlayView extends View {
        Bitmap frame;
        final Paint imgPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
        final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Paint borderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Paint closeBgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Paint closeLinePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        final RectF closeRect = new RectF();
        final RectF resizeRect = new RectF();
        final WindowManager wm;
        final WindowManager.LayoutParams lp;
        final Runnable onClose;
        float downRawX, downRawY;
        int startX, startY, startW, startH;
        int mode; // 1 drag, 2 close, 3 resize
        boolean moved;

        OverlayView(Context c, WindowManager wm, WindowManager.LayoutParams lp, Runnable onClose) {
            super(c);
            this.wm = wm; this.lp = lp; this.onClose = onClose;
            bgPaint.setColor(0xCC101010);
            borderPaint.setStyle(Paint.Style.STROKE);
            borderPaint.setStrokeWidth(2f);
            borderPaint.setColor(0x99FFFFFF);
            closeBgPaint.setColor(0xAA000000);
            closeLinePaint.setStyle(Paint.Style.STROKE);
            closeLinePaint.setStrokeWidth(4f);
            closeLinePaint.setColor(Color.WHITE);
        }

        void setFrame(Bitmap b) {
            frame = b;
            invalidate();
        }

        @Override protected void onDraw(Canvas canvas) {
            int w = getWidth(), h = getHeight();
            float r = Math.min(16f, Math.min(w, h) / 6f);
            canvas.drawRoundRect(0, 0, w, h, r, r, bgPaint);
            Bitmap b = frame;
            if (b != null && !b.isRecycled() && b.getWidth() > 0 && b.getHeight() > 0) {
                float scale = Math.min((float) w / b.getWidth(), (float) h / b.getHeight());
                float dw = b.getWidth() * scale, dh = b.getHeight() * scale;
                float left = (w - dw) / 2f, top = (h - dh) / 2f;
                android.graphics.Rect src = new android.graphics.Rect(0, 0, b.getWidth(), b.getHeight());
                android.graphics.RectF dst = new android.graphics.RectF(left, top, left + dw, top + dh);
                canvas.drawBitmap(b, src, dst, imgPaint);
            }
            canvas.drawRoundRect(0, 0, w, h, r, r, borderPaint);
            float cs = Math.min(56f, Math.min(w, h) / 4f);
            closeRect.set(w - cs, 0, w, cs);
            canvas.drawRect(closeRect, closeBgPaint);
            float pad = cs * 0.3f;
            canvas.drawLine(closeRect.left + pad, closeRect.top + pad, closeRect.right - pad, closeRect.bottom - pad, closeLinePaint);
            canvas.drawLine(closeRect.right - pad, closeRect.top + pad, closeRect.left + pad, closeRect.bottom - pad, closeLinePaint);
            float rs = Math.min(44f, Math.min(w, h) / 5f);
            resizeRect.set(w - rs, h - rs, w, h);
            float p2 = rs * 0.28f;
            canvas.drawLine(w - p2, h - p2, w - p2, h - rs * 0.5f, closeLinePaint);
            canvas.drawLine(w - p2, h - p2, w - rs * 0.5f, h - p2, closeLinePaint);
            canvas.drawLine(w - rs * 0.55f, h - p2, w - p2, h - rs * 0.55f, closeLinePaint);
        }

        @Override public boolean onTouchEvent(android.view.MotionEvent ev) {
            switch (ev.getActionMasked()) {
                case android.view.MotionEvent.ACTION_DOWN:
                    downRawX = ev.getRawX(); downRawY = ev.getRawY();
                    startX = lp.x; startY = lp.y; startW = lp.width; startH = lp.height;
                    moved = false;
                    if (closeRect.contains(ev.getX(), ev.getY())) mode = 2;
                    else if (resizeRect.contains(ev.getX(), ev.getY())) mode = 3;
                    else mode = 1;
                    return true;
                case android.view.MotionEvent.ACTION_MOVE:
                    float dx = ev.getRawX() - downRawX, dy = ev.getRawY() - downRawY;
                    if (Math.abs(dx) > 8 || Math.abs(dy) > 8) moved = true;
                    if (!moved) return true;
                    android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
                    if (mode == 3) {
                        int maxW = Math.max(120, dm.widthPixels - lp.x);
                        int maxH = Math.max(120, dm.heightPixels - lp.y);
                        float ratio = startH / (float) Math.max(1, startW);
                        int nw = Math.max(120, startW + (int) dx);
                        int nh = Math.round(nw * ratio);
                        if (nh > maxH) { nh = maxH; nw = Math.round(nh / ratio); }
                        if (nw > maxW) { nw = maxW; nh = Math.round(nw * ratio); }
                        lp.width = Math.max(120, nw);
                        lp.height = Math.max(120, nh);
                    } else if (mode == 1) {
                        int maxX = Math.max(0, dm.widthPixels - lp.width);
                        int maxY = Math.max(0, dm.heightPixels - lp.height);
                        lp.x = Math.max(0, Math.min(maxX, startX + (int) dx));
                        lp.y = Math.max(0, Math.min(maxY, startY + (int) dy));
                    }
                    try { wm.updateViewLayout(this, lp); } catch (Throwable ignored) {}
                    return true;
                case android.view.MotionEvent.ACTION_UP:
                    if (!moved) {
                        if (mode == 2 && onClose != null) onClose.run();
                        return true;
                    }
                    if (mode == 1) {
                        android.util.DisplayMetrics dm2 = getResources().getDisplayMetrics();
                        int sw = dm2.widthPixels, sh = dm2.heightPixels;
                        if (lp.x < sw / 6) lp.x = 0;
                        else if (lp.x + lp.width > sw * 5 / 6) lp.x = Math.max(0, sw - lp.width);
                        if (lp.y < sh / 6) lp.y = 0;
                        else if (lp.y + lp.height > sh * 5 / 6) lp.y = Math.max(0, sh - lp.height);
                    }
                    try { wm.updateViewLayout(this, lp); } catch (Throwable ignored) {}
                    return true;
            }
            return false;
        }
    }

    // ---------- floating preview overlay ----------
    static void ensureOverlayThread() {
        if (overlayThread == null) {
            overlayThread = new HandlerThread("andcli-overlay");
            overlayThread.start();
            overlayHandler = new Handler(overlayThread.getLooper());
        }
    }

    static WindowManager overlayWm() {
        if (overlayWm != null) return overlayWm;
        try {
            if (shellContext == null) shellContext = makeShellContext(Looper.getMainLooper());
            Object o = shellContext.getSystemService(Context.WINDOW_SERVICE);
            if (o instanceof WindowManager) overlayWm = (WindowManager) o;
        } catch (Throwable ignored) {}
        return overlayWm;
    }

    static void runOverlay(Runnable r) {
        ensureOverlayThread();
        if (Thread.currentThread() == overlayThread) { r.run(); return; }
        final java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
        final Throwable[] err = new Throwable[1];
        overlayHandler.post(new Runnable() {
            @Override public void run() {
                try { r.run(); } catch (Throwable t) { err[0] = t; }
                finally { latch.countDown(); }
            }
        });
        try { latch.await(5, java.util.concurrent.TimeUnit.SECONDS); } catch (InterruptedException ignored) {}
        if (err[0] != null) throw new RuntimeException(err[0]);
    }

    static void removeOverlayInternal() {
        if (overlayTick != null && overlayHandler != null) {
            overlayHandler.removeCallbacks(overlayTick);
            overlayTick = null;
        }
        if (overlayView != null && overlayWm != null) {
            try { overlayWm.removeView(overlayView); } catch (Throwable ignored) {}
        }
        overlayView = null;
        overlayImage = null;
        overlayLp = null;
        overlayShown = false;
        overlayDisplay = -1;
        overlayTicks = 0;
        overlayHasFrame = false;
        overlayOpacity = 0;
        overlayOpacity = 0;
        if (overlayThumb != null) {
            if (!overlayThumb.isRecycled()) overlayThumb.recycle();
            overlayThumb = null;
            overlayThumbCanvas = null;
        }
    }

    static String showOverlay(int displayId, int x, int y, int width, int height, int opacityPct) {
        VDisplay v = vdisplays.get(displayId);
        if (v == null) return err("not_found", "no such virtual display: " + displayId);
        if (width <= 0) width = 300;
        if (height <= 0) height = Math.max(1, width * v.height / v.width);
        touchDisplay(displayId);
        final WindowManager wm = overlayWm();
        if (wm == null) return err("no_window_manager", "cannot get WindowManager");
        int sw = 1080, sh = 2400;
        try {
            android.util.DisplayMetrics dm = new android.util.DisplayMetrics();
            wm.getDefaultDisplay().getRealMetrics(dm);
            sw = dm.widthPixels; sh = dm.heightPixels;
        } catch (Throwable ignored) {}
        if (width > sw) width = sw;
        if (height > sh) height = sh;
        if (width < 120) width = 120;
        if (height < 120) height = 120;
        if (x < 0) x = 0;
        if (y < 0) y = 0;
        if (x + width > sw) x = Math.max(0, sw - width);
        if (y + height > sh) y = Math.max(0, sh - height);
        final int fw = width, fh = height, fx = x, fy = y;
        try {
            runOverlay(new Runnable() {
                @Override public void run() {
                    removeOverlayInternal();
                    WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                        fw, fh, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                        PixelFormat.TRANSLUCENT);
                    lp.gravity = Gravity.TOP | Gravity.START;
                    lp.x = fx; lp.y = fy;
                    lp.alpha = Math.max(0.25f, Math.min(1f, opacityPct / 100f));
                    lp.packageName = "com.android.shell";
                    lp.setTitle("andcli-preview");
                    OverlayView root = new OverlayView(shellContext, wm, lp, new Runnable() {
                        @Override public void run() { onOverlayUserClose(); }
                    });
                    wm.addView(root, lp);
                    overlayView = root;
                    overlayLp = lp;
                    overlayDisplay = displayId;
                    overlayShown = true;

                    final VDisplay vd = vdisplays.get(displayId);
                    overlayTicks = 0;
                    overlayHasFrame = false;
                    overlayOpacity = opacityPct;
                    overlayThumb = null;
                    overlayThumbCanvas = null;
                    overlayTick = new Runnable() {
                        @Override public void run() {
                            if (!overlayShown || !(overlayView instanceof OverlayView) || vd == null) return;
                            try {
                                final int tw = overlayLp != null ? Math.max(1, overlayLp.width) : fw;
                                final int th = overlayLp != null ? Math.max(1, overlayLp.height) : fh;
                                synchronized (vd) {
                                    Bitmap src = vd.latest;
                                    if (src != null && !src.isRecycled()) {
                                        if (overlayThumb == null || overlayThumb.isRecycled()
                                                || overlayThumb.getWidth() != tw || overlayThumb.getHeight() != th) {
                                            if (overlayThumb != null && !overlayThumb.isRecycled()) overlayThumb.recycle();
                                            overlayThumb = Bitmap.createBitmap(Math.max(1, tw), Math.max(1, th), Bitmap.Config.ARGB_8888);
                                            overlayThumbCanvas = new Canvas(overlayThumb);
                                        }
                                        if (overlayThumbCanvas != null) {
                                            float scale = Math.min((float) tw / src.getWidth(), (float) th / src.getHeight());
                                            float dw = src.getWidth() * scale, dh = src.getHeight() * scale;
                                            float left = (tw - dw) / 2f, top = (th - dh) / 2f;
                                            Rect srect = new Rect(0, 0, src.getWidth(), src.getHeight());
                                            RectF drect = new RectF(left, top, left + dw, top + dh);
                                            overlayThumbCanvas.drawColor(0xFF000000);
                                            overlayThumbCanvas.drawBitmap(src, srect, drect, overlayThumbPaint);
                                            ((OverlayView) overlayView).setFrame(overlayThumb);
                                            overlayHasFrame = true;
                                        }
                                    }
                                }
                                overlayTicks++;
                            } catch (Throwable ignored) {}
                            if (overlayShown && overlayHandler != null) overlayHandler.postDelayed(this, 250);
                        }
                    };
                    overlayHandler.post(overlayTick);
                }
            });
        } catch (Throwable t) {
            return err("overlay_failed", String.valueOf(t));
        }
        return "{\"ok\":true,\"cmd\":\"overlay_show\",\"display\":" + displayId
            + ",\"x\":" + fx + ",\"y\":" + fy + ",\"width\":" + fw + ",\"height\":" + fh
            + ",\"opacity\":" + opacityPct + ",\"close_action\":" + q(overlayCloseAction) + "}";
    }

    static String extractProviderJson(String out) {
        if (out == null) return null;
        int idx = out.indexOf("result=");
        if (idx < 0) return null;
        int st = out.indexOf("{", idx);
        if (st < 0) return null;
        int en = out.indexOf(", ok=", st);
        if (en > st) return out.substring(st, en);
        int last = out.lastIndexOf("}");
        return last > st ? out.substring(st, last + 1) : null;
    }

    static Map<String, Object> loadAppSettings() {
        String raw = null;
        try {
            if (shellContext == null) shellContext = makeShellContext(Looper.getMainLooper());
            android.os.Bundle b = shellContext.getContentResolver().call(
                android.net.Uri.parse("content://com.andcli/settings"), "settings", null, null);
            raw = b == null ? null : b.getString("result");
        } catch (Throwable ignored) {}
        if (raw != null && raw.startsWith("{")) {
            try {
                Map<String, Object> m = parseFlatJson(raw);
                if (boolOf(m.get("ok"), false)) return m;
            } catch (Throwable ignored) {}
        }
        try {
            String out = execShell("content call --uri content://com.andcli/settings --method settings");
            raw = extractProviderJson(out);
            if (raw != null) {
                Map<String, Object> m = parseFlatJson(raw);
                if (boolOf(m.get("ok"), false)) return m;
            }
        } catch (Throwable ignored) {}
        return null;
    }

    static Map<String, Object> readSettings() {
        Map<String, Object> m = loadAppSettings();
        Map<String, Object> s = new HashMap<>();
        String ca = m == null ? "hide" : str(m.get("close_action"));
        if (!"destroy".equals(ca) && !"stop_app".equals(ca)) ca = "hide";
        int w = m == null ? 300 : intOf(m.get("width"), 300);
        int x = m == null ? 30 : intOf(m.get("x"), 30);
        int y = m == null ? 260 : intOf(m.get("y"), 260);
        int op = m == null ? 100 : intOf(m.get("opacity"), 100);
        if (w < 120) w = 120;
        if (w > 1000) w = 1000;
        if (x < 0) x = 0;
        if (y < 0) y = 0;
        if (op < 30) op = 30;
        if (op > 100) op = 100;
        String cm = m == null ? "auto" : str(m.get("control_mode"));
        if (!"root".equals(cm) && !"shizuku".equals(cm) && !"adb".equals(cm) && !"shell".equals(cm)) cm = "auto";
        s.put("close_action", ca);
        s.put("control_mode", cm);
        s.put("width", w); s.put("x", x); s.put("y", y); s.put("opacity", op);
        return s;
    }

    static String settingsCmd() {
        Map<String, Object> s = readSettings();
        return "{\"ok\":true,\"cmd\":\"settings\""
            + ",\"close_action\":" + q(str(s.get("close_action")))
            + ",\"control_mode\":" + q(str(s.get("control_mode")))
            + ",\"width\":" + s.get("width")
            + ",\"x\":" + s.get("x") + ",\"y\":" + s.get("y")
            + ",\"opacity\":" + s.get("opacity") + "}";
    }

    static String settingsSetCmd(Map<String, Object> req) {
        StringBuilder j = new StringBuilder("{");
        boolean first = true;
        if (req.containsKey("close_action")) {
            String ca = str(req.get("close_action"));
            if (!"destroy".equals(ca) && !"stop_app".equals(ca)) ca = "hide";
            j.append("\"close_action\":").append(q(ca));
            first = false;
        }
        if (req.containsKey("control_mode")) {
            String cm = str(req.get("control_mode"));
            if (!"root".equals(cm) && !"shizuku".equals(cm) && !"adb".equals(cm) && !"shell".equals(cm)) cm = "auto";
            if (!first) j.append(",");
            j.append("\"control_mode\":").append(q(cm));
            first = false;
        }
        String[] keys = new String[]{"width", "x", "y", "opacity"};
        int[] los = new int[]{120, 0, 0, 30};
        int[] his = new int[]{1000, 2400, 2400, 100};
        for (int i = 0; i < keys.length; i++) {
            if (req.containsKey(keys[i])) {
                int v = intOf(req.get(keys[i]), los[i]);
                if (v < los[i]) v = los[i];
                if (v > his[i]) v = his[i];
                if (!first) j.append(",");
                j.append("\"").append(keys[i]).append("\":").append(v);
                first = false;
            }
        }
        j.append("}");
        String raw = null;
        try {
            if (shellContext == null) shellContext = makeShellContext(Looper.getMainLooper());
            android.os.Bundle b = shellContext.getContentResolver().call(
                android.net.Uri.parse("content://com.andcli/settings"), "settings_set", j.toString(), null);
            raw = b == null ? null : b.getString("result");
        } catch (Throwable ignored) {}
        if (raw == null || !raw.startsWith("{")) {
            try {
                String out = execShell("content call --uri content://com.andcli/settings --method settings_set --arg '" + j + "'");
                raw = extractProviderJson(out);
            } catch (Throwable ignored) {}
        }
        if (raw == null || !raw.startsWith("{")) return err("settings_failed", "could not update app settings");
        try {
            Map<String, Object> m = parseFlatJson(raw);
            String cm = str(m.get("control_mode"));
            if (cm == null) cm = "auto";
            if (!"root".equals(cm) && !"shizuku".equals(cm) && !"adb".equals(cm) && !"shell".equals(cm)) cm = "auto";
            File f = new File("/data/local/tmp/andcli/control");
            File d = f.getParentFile();
            if (d != null) d.mkdirs();
            FileOutputStream fos = new FileOutputStream(f, false);
            fos.write((cm + "\n").getBytes(StandardCharsets.UTF_8));
            fos.close();
            try { f.setReadable(true, false); } catch (Throwable ignored) {}
        } catch (Throwable ignored) {}
        try { applyOverlaySettingsLive(); } catch (Throwable ignored) {}
        return raw;
    }

    static void applyOverlaySettingsLive() {
        final Map<String, Object> s = readSettings();
        final String ca = str(s.get("close_action"));
        final int op = intOf(s.get("opacity"), 100);
        if (ca != null) overlayCloseAction = ca;
        if (overlayShown) {
            try {
                runOverlay(new Runnable() {
                    @Override public void run() {
                        if (overlayLp != null) {
                            overlayLp.alpha = Math.max(0.25f, Math.min(1f, op / 100f));
                            overlayOpacity = op;
                            try { overlayWm.updateViewLayout(overlayView, overlayLp); } catch (Throwable ignored) {}
                        }
                    }
                });
            } catch (Throwable ignored) {}
        }
    }

    static String reloadOverlayCmd() {
        applyOverlaySettingsLive();
        Map<String, Object> s = readSettings();
        return "{\"ok\":true,\"cmd\":\"overlay_reload\",\"shown\":" + jbool(overlayShown)
            + ",\"display\":" + overlayDisplay
            + ",\"opacity\":" + intOf(s.get("opacity"), 100)
            + ",\"close_action\":" + q(str(s.get("close_action"))) + "}";
    }

    static boolean isSafeStopPackage(String pkg) {
        if (pkg == null || pkg.isEmpty()) return false;
        if (pkg.equals("android") || pkg.equals("com.android.systemui")
            || pkg.equals("com.android.launcher3") || pkg.equals("com.android.settings")
            || pkg.equals("com.android.phone") || pkg.equals("com.android.server.telecom")
            || pkg.equals("com.andcli") || pkg.startsWith("com.android.systemui")) return false;
        return pkg.matches("[A-Za-z0-9_.]+");
    }

    static void onOverlayUserClose() {
        int disp = overlayDisplay;
        String action = overlayCloseAction;
        hideOverlayQuiet();
        if (disp < 0) return;
        long now = System.currentTimeMillis();
        if ("destroy".equals(action)) {
            destroyVDisplay(disp);
            lastOverlayClose = "{\"time\":" + now + ",\"action\":\"destroy\",\"display\":" + disp + ",\"ok\":true}";
        } else if ("stop_app".equals(action)) {
            try { readTree(1, false, disp); } catch (Throwable ignored) {}
            String pkg = displayPkg.get(disp);
            destroyVDisplay(disp);
            boolean ok = false;
            if (isSafeStopPackage(pkg)) {
                try { execShell("am force-stop " + pkg); } catch (Throwable ignored) {}
                String alive = "";
                try { alive = execShell("pidof " + pkg); } catch (Throwable ignored) {}
                ok = alive.trim().isEmpty();
            }
            lastOverlayClose = "{\"time\":" + now + ",\"action\":\"stop_app\",\"display\":" + disp
                + ",\"pkg\":" + q(pkg) + ",\"ok\":" + jbool(ok) + "}";
        } else {
            lastOverlayClose = "{\"time\":" + now + ",\"action\":\"hide\",\"display\":" + disp + ",\"ok\":true}";
        }
    }

    static String overlayShowCmd(Map<String, Object> req) {
        Map<String, Object> s = readSettings();
        int dw = intOf(s.get("width"), 300);
        int dx = intOf(s.get("x"), 30);
        int dy = intOf(s.get("y"), 260);
        int dop = intOf(s.get("opacity"), 100);
        String ca = str(s.get("close_action"));
        if (!"destroy".equals(ca) && !"stop_app".equals(ca)) ca = "hide";
        int display = intOf(req.get("display"), -1);
        int x = req.containsKey("x") ? intOf(req.get("x"), dx) : dx;
        int y = req.containsKey("y") ? intOf(req.get("y"), dy) : dy;
        int width = req.containsKey("width") ? intOf(req.get("width"), dw) : dw;
        int height = req.containsKey("height") ? intOf(req.get("height"), 0) : 0;
        overlayCloseAction = ca;
        return showOverlay(display, x, y, width, height, dop);
    }

    static void hideOverlayQuiet() {
        try {
            runOverlay(new Runnable() {
                @Override public void run() { removeOverlayInternal(); }
            });
        } catch (Throwable ignored) { removeOverlayInternal(); }
    }

    static String hideOverlay() {
        try {
            runOverlay(new Runnable() {
                @Override public void run() { removeOverlayInternal(); }
            });
        } catch (Throwable t) {
            return err("overlay_failed", String.valueOf(t));
        }
        return "{\"ok\":true,\"cmd\":\"overlay_hide\"}";
    }

    static String overlayStatus() {
        String pos = "";
        if (overlayLp != null) pos = ",\"x\":" + overlayLp.x + ",\"y\":" + overlayLp.y + ",\"width\":" + overlayLp.width + ",\"height\":" + overlayLp.height;
        return "{\"ok\":true,\"cmd\":\"overlay_status\",\"shown\":" + jbool(overlayShown)
            + ",\"display\":" + overlayDisplay + ",\"has_frame\":" + jbool(overlayHasFrame)
            + ",\"ticks\":" + overlayTicks + pos
            + ",\"opacity\":" + overlayOpacity
            + ",\"close_action\":" + q(overlayCloseAction)
            + ",\"last_close\":" + (lastOverlayClose.isEmpty() ? "null" : lastOverlayClose)
            + "}";
    }


    static boolean injectKeyWithMeta(int code, int meta, int displayId) {
        long t = SystemClock.uptimeMillis();
        KeyEvent d = new KeyEvent(t, t, KeyEvent.ACTION_DOWN, code, 0, meta);
        boolean ok = inject(d, displayId, 2);
        KeyEvent u = new KeyEvent(t, SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, code, 0, meta);
        ok = inject(u, displayId, 2) && ok;
        return ok;
    }

    static boolean pasteText(String text, int displayId) {
        try {
            if (shellContext == null) shellContext = makeShellContext(Looper.getMainLooper());
            android.content.ClipboardManager cm = (android.content.ClipboardManager) shellContext.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm == null) return false;
            cm.setPrimaryClip(android.content.ClipData.newPlainText("andcli", text));
            sleep(120);
            injectKeyWithMeta(KeyEvent.KEYCODE_A, KeyEvent.META_CTRL_ON, displayId);
            sleep(80);
            injectKeyWithMeta(KeyEvent.KEYCODE_V, KeyEvent.META_CTRL_ON, displayId);
            return true;
        } catch (Throwable t) { return false; }
    }

    static long longOf(Object o, long def) {
        if (o == null) return def;
        try { return o instanceof Number ? ((Number) o).longValue() : Long.parseLong(o.toString()); } catch (Throwable t) { return def; }
    }


    // ---------- ML Kit OCR via the companion app process (127.0.0.1:17892) ----------
    static String callOcrServer(byte[] imageBytes) {
        java.net.Socket sock = new java.net.Socket();
        try {
            sock.connect(new java.net.InetSocketAddress("127.0.0.1", 17892), 800);
            sock.setSoTimeout(25000);
            java.io.OutputStream out = sock.getOutputStream();
            out.write("{\"cmd\":\"ocr\"}\n".getBytes(StandardCharsets.UTF_8));
            java.io.DataOutputStream dos = new java.io.DataOutputStream(out);
            dos.writeInt(imageBytes.length);
            dos.write(imageBytes);
            dos.flush();
            BufferedReader r = new BufferedReader(new InputStreamReader(sock.getInputStream(), StandardCharsets.UTF_8));
            return r.readLine();
        } catch (Throwable t) {
            return null;
        } finally {
            try { sock.close(); } catch (Throwable ignored) {}
        }
    }

    static String ocrCmd(Map<String, Object> req, long t0) {
        int display = intOf(req.get("display"), 0);
        long tShot = SystemClock.uptimeMillis();
        Bitmap bmp = null;
        if (display != 0) {
            VDisplay v = vdisplays.get(display);
            if (v == null) return err("not_found", "no such virtual display: " + display);
            touchDisplay(display);
            long dl = SystemClock.uptimeMillis() + 1500;
            while (v.latest == null && SystemClock.uptimeMillis() < dl) sleep(30);
            synchronized (v) {
                if (v.latest != null) bmp = v.latest.copy(Bitmap.Config.ARGB_8888, false);
            }
        } else {
            bmp = automation.takeScreenshot();
        }
        long shotMs = SystemClock.uptimeMillis() - tShot;
        if (bmp == null) return err("screenshot_failed", "no frame available");
        byte[] jpeg;
        try {
            java.io.ByteArrayOutputStream baos = new java.io.ByteArrayOutputStream();
            bmp.compress(Bitmap.CompressFormat.JPEG, 92, baos);
            jpeg = baos.toByteArray();
        } finally {
            try { bmp.recycle(); } catch (Throwable ignored) {}
        }
        String resp = callOcrServer(jpeg);
        if (resp == null) {
            // start the OCR companion app (foreground service starts from MainActivity)
            execShell("am start-foreground-service -n com.andcli/.OcrService >/dev/null 2>&1");
            for (int i = 0; i < 20 && resp == null; i++) {
                sleep(250);
                resp = callOcrServer(jpeg);
            }
        }
        if (resp == null) return err("ocr_unavailable", "ML Kit OCR service not reachable on 127.0.0.1:17892 (install/start com.andcli app)");
        long totalMs = SystemClock.uptimeMillis() - t0;
        if (resp.startsWith("{\"ok\":true,")) {
            resp = "{\"ok\":true,\"display\":" + display + "," + resp.substring("{\"ok\":true,".length());
            if (resp.endsWith("}")) resp = resp.substring(0, resp.length() - 1) + ",\"shot_ms\":" + shotMs + ",\"total_ms\":" + totalMs + "}";
        }
        return resp;
    }



    static long relevantQuietFor(int display) {
        Long at = relevantEventAt.get(display);
        if (at == null) return 1000000L;
        return Math.max(0L, SystemClock.uptimeMillis() - at);
    }

    static class StableResult {
        boolean stable;
        boolean appWindow;
        long ms, quietMs;
        String hash;
        int samples;
    }

    /** Wait until the app-window tree hash stays unchanged for [needSamples] samples and events are quiet (or extra samples pass). */
    static StableResult awaitStable(int display, long capMs, long quietMs, long intervalMs, int needSamples, String initialHash) {
        StableResult r = new StableResult();
        long t0 = SystemClock.uptimeMillis();
        long deadline = t0 + Math.max(50, capMs);
        TreeResult initTr = readTree(1, false, display);
        String lastHash = initialHash != null ? initialHash : initTr.hash;
        r.appWindow = initTr.hasApp;
        int stableSamples = 0;
        int consecutive = 0;
        while (SystemClock.uptimeMillis() < deadline) {
            sleep(Math.max(20, intervalMs));
            TreeResult cur = readTree(1, false, display);
            String h = cur.hash;
            r.appWindow = cur.hasApp;
            r.samples++;
            r.quietMs = relevantQuietFor(display);
            if (h.equals(lastHash)) {
                consecutive++;
                if (r.quietMs >= quietMs || consecutive >= needSamples + 1) {
                    stableSamples++;
                    if (stableSamples >= Math.max(1, needSamples)) {
                        r.stable = true;
                        r.hash = h;
                        r.ms = SystemClock.uptimeMillis() - t0;
                        return r;
                    }
                }
            } else {
                stableSamples = 0;
                consecutive = 0;
            }
            lastHash = h;
        }
        r.stable = false;
        r.hash = lastHash;
        r.ms = SystemClock.uptimeMillis() - t0;
        r.quietMs = relevantQuietFor(display);
        return r;
    }

    static String stableJsonField(boolean stable, long ms, long quietMs, int samples, boolean changed, boolean includeChanged) {
        StringBuilder sb = new StringBuilder();
        if (includeChanged) sb.append(",\"changed\":").append(jbool(changed));
        sb.append(",\"stable\":").append(jbool(stable))
          .append(",\"stable_ms\":").append(ms)
          .append(",\"quiet_ms\":").append(quietMs)
          .append(",\"stable_samples\":").append(samples);
        return sb.toString();
    }

    /** Wait for first change after an action, then wait for stability. Returns JSON fragment. */
    static String waitStableAfterAction(int display, String beforeHash, long changeTimeoutMs, long stableTimeoutMs,
                                        long quietMs, long intervalMs, int needSamples) {
        long t0 = SystemClock.uptimeMillis();
        long changeDeadline = t0 + Math.max(0, changeTimeoutMs);
        boolean changed = beforeHash == null;
        long lastEc = relevantEventSeq;
        while (!changed && SystemClock.uptimeMillis() < changeDeadline) {
            if (!readTree(1, false, display).hash.equals(beforeHash)) { changed = true; break; }
            sleep(30);
        }
        long changeMs = SystemClock.uptimeMillis() - t0;
        StableResult sr = awaitStable(display, stableTimeoutMs, quietMs, intervalMs, needSamples, null);
        StringBuilder sb = new StringBuilder();
        sb.append(",\"changed\":").append(jbool(changed))
          .append(",\"change_ms\":").append(changeMs)
          .append(",\"app_window\":").append(jbool(sr.appWindow))
          .append(",\"stable\":").append(jbool(sr.stable))
          .append(",\"stable_ms\":").append(sr.ms)
          .append(",\"quiet_ms\":").append(sr.quietMs)
          .append(",\"stable_samples\":").append(sr.samples);
        return sb.toString();
    }

    /** Verify or wait for the app-window tree hash to change after an action. Returns JSON fragment like ,"changed":true,"wait_ms":123 */
    static String waitAfterAction(int display, String beforeHash, boolean verify, boolean waitChange, int timeoutMs) {
        if (!verify && !waitChange) return "";
        if (verify && !waitChange) {
            sleep(120);
            boolean changed = !readTree(1, false, display).hash.equals(beforeHash);
            return ",\"changed\":" + jbool(changed);
        }
        long t0 = SystemClock.uptimeMillis();
        long deadline = t0 + Math.max(100, timeoutMs);
        boolean changed = false;
        long lastEc = eventCount;
        long lastCheck = 0;
        while (SystemClock.uptimeMillis() < deadline) {
            long now = SystemClock.uptimeMillis();
            if (eventCount != lastEc || now - lastCheck >= 200) {
                lastEc = eventCount;
                lastCheck = now;
                if (!readTree(1, false, display).hash.equals(beforeHash)) {
                    changed = true;
                    break;
                }
            }
            sleep(30);
        }
        long elapsed = SystemClock.uptimeMillis() - t0;
        return ",\"changed\":" + jbool(changed) + ",\"wait_ms\":" + elapsed;
    }

    // ---------- command dispatch ----------
    static String handle(Map<String, Object> req) {
        String cmd = str(req.get("cmd"));
        long t0 = SystemClock.uptimeMillis();
        try {
            if ("ping".equals(cmd)) {
                return "{\"ok\":true,\"cmd\":\"ping\",\"pid\":" + android.os.Process.myPid() + ",\"uid\":" + android.os.Process.myUid() + ",\"sdk\":" + Build.VERSION.SDK_INT + "}";
            }
            if ("info".equals(cmd)) {
                long now = SystemClock.uptimeMillis();
                return "{\"ok\":true,\"cmd\":\"info\",\"pid\":" + android.os.Process.myPid() + ",\"uid\":" + android.os.Process.myUid()
                    + ",\"sdk\":" + Build.VERSION.SDK_INT + ",\"model\":" + q(Build.MODEL) + ",\"device\":" + q(Build.DEVICE)
                    + ",\"screen\":{\"width\":" + screenW + ",\"height\":" + screenH + "}"
                    + ",\"snapshot\":" + snapshotSeq + ",\"refs\":" + refs.size()
                    + ",\"event_count\":" + eventCount + ",\"last_event_age_ms\":" + (lastEventAt == 0 ? -1 : now - lastEventAt)
                    + ",\"vdisplays\":" + vdisplays.size()
                    + ",\"idle_timeout_ms\":" + daemonIdleTimeoutMs
                    + ",\"idle_ms\":" + (now - lastActivityAt) + "}";
            }
            if ("observe".equals(cmd)) {
                int max = intOf(req.get("max"), 250);
                boolean texts = boolOf(req.get("texts"), false);
                int display = intOf(req.get("display"), 0);
                int depth = intOf(req.get("depth"), 80);
                String filter = str(req.get("filter"));
                touchDisplay(display);
                return readTree(max, texts, display, depth, filter).json;
            }
            if ("vdisplay_create".equals(cmd)) {
                return createVDisplay(intOf(req.get("width"), 1080), intOf(req.get("height"), 2400), intOf(req.get("dpi"), 356),
                    longOf(req.get("idle_timeout"), 0));
            }
            if ("vdisplay_destroy".equals(cmd)) {
                if (boolOf(req.get("all"), false)) return destroyAllVDisplays();
                return destroyVDisplay(intOf(req.get("display"), -1));
            }
            if ("vdisplay_destroy_all".equals(cmd)) {
                return destroyAllVDisplays();
            }
            if ("vdisplay_list".equals(cmd)) {
                return listVDisplays();
            }
            if ("overlay_show".equals(cmd)) {
                return overlayShowCmd(req);
            }
            if ("settings".equals(cmd)) {
                return settingsCmd();
            }
            if ("settings_set".equals(cmd)) {
                return settingsSetCmd(req);
            }
            if ("overlay_reload".equals(cmd)) {
                return reloadOverlayCmd();
            }
            if ("overlay_hide".equals(cmd)) {
                return hideOverlay();
            }
            if ("overlay_status".equals(cmd)) {
                return overlayStatus();
            }
            if ("power_info".equals(cmd)) {
                return powerInfo();
            }
            if ("keepawake".equals(cmd)) {
                return keepAwakeCmd(str(req.get("action")));
            }
            if ("tap_text".equals(cmd)) {
                String text = str(req.get("text"));
                if (text == null || text.isEmpty()) return err("bad_args", "need text");
                int display = intOf(req.get("display"), 0);
                touchDisplay(display);
                String needle = text.toLowerCase();
                boolean exact = boolOf(req.get("exact"), false);
                int findTimeout = intOf(req.get("find_timeout"), 3000);
                long findT0 = SystemClock.uptimeMillis();
                long findDeadline = findT0 + Math.max(0, findTimeout);
                int polls = 0;
                Elem best = null;
                TreeResult foundTr = null;
                while (true) {
                    TreeResult tr = readTree(400, false, display);
                    polls++;
                    int bestScore = Integer.MAX_VALUE;
                    for (Elem e : refs.values()) {
                        if (e.display != display) continue;
                        String lab = e.label == null ? "" : e.label;
                        String desc = e.desc == null ? "" : e.desc;
                        String hay = (lab + " " + desc).toLowerCase();
                        boolean match;
                        if (exact) match = lab.toLowerCase().equals(needle) || desc.toLowerCase().equals(needle);
                        else match = hay.contains(needle);
                        if (!match || !e.enabled) continue;
                        int score = 0;
                        if (!exact && !lab.toLowerCase().equals(needle)) score += 2;
                        if (!e.clickable) score += 4;
                        if (e.secret) score += 100;
                        int area = (e.x2 - e.x1) * (e.y2 - e.y1);
                        if (score < bestScore || (score == bestScore && best != null && area < (best.x2 - best.x1) * (best.y2 - best.y1))) {
                            best = e; bestScore = score;
                        }
                    }
                    if (best != null) { foundTr = tr; break; }
                    long now = SystemClock.uptimeMillis();
                    if (now >= findDeadline) {
                        return "{\"ok\":false,\"code\":\"text_not_found\",\"error\":" + q("no element matching: " + text + " within " + findTimeout + "ms")
                            + ",\"display\":" + display + ",\"polls\":" + polls + ",\"elapsed_ms\":" + (now - findT0)
                            + ",\"hint\":\"use observe/screenshot/ocr to inspect, or increase --find-timeout\"}";
                    }
                    long seq = relevantEventSeq;
                    long fallbackAt = Math.min(findDeadline, now + 150);
                    while (SystemClock.uptimeMillis() < fallbackAt) {
                        if (relevantEventSeq != seq) break;
                        sleep(20);
                    }
                }
                long findMs = SystemClock.uptimeMillis() - findT0;
                int x = best.centerX(), y = best.centerY();
                boolean waitChange = boolOf(req.get("wait_change"), false);
                boolean waitStable = boolOf(req.get("wait_stable"), false);
                int waitTimeout = intOf(req.get("wait_timeout"), 4000);
                int stableTimeout = intOf(req.get("stable_timeout"), 1500);
                int quietMs = intOf(req.get("quiet"), 120);
                int intervalMs = intOf(req.get("interval"), 60);
                int needSamples = intOf(req.get("samples"), 2);
                int changeTimeout = intOf(req.get("change_timeout"), 600);
                String beforeHash = (waitChange || waitStable) ? foundTr.hash : null;
                long ms = tapAt(x, y, 0, display);
                if (ms < 0) return err("inject_failed", "injectInputEvent returned false");
                String vf = waitStable ? waitStableAfterAction(display, beforeHash, changeTimeout, stableTimeout, quietMs, intervalMs, needSamples)
                    : waitAfterAction(display, beforeHash, false, waitChange, waitTimeout);
                return "{\"ok\":true,\"cmd\":\"tap_text\",\"text\":" + q(best.label) + ",\"ref\":" + q(best.ref)
                    + ",\"x\":" + x + ",\"y\":" + y + ",\"display\":" + display + ",\"polls\":" + polls
                    + ",\"find_ms\":" + findMs + ",\"inject_ms\":" + ms + vf + "}";
            }
            if ("tap".equals(cmd)) {
                int x, y, display = intOf(req.get("display"), -1);
                String ref = str(req.get("ref"));
                if (ref != null && !ref.isEmpty()) {
                    Elem e = refs.get(ref);
                    if (e == null) return err("ref_not_found", "no such ref: " + ref + " (call observe first)");
                    x = e.centerX(); y = e.centerY();
                    if (display < 0) display = e.display;
                } else {
                    x = intOf(req.get("x"), -1); y = intOf(req.get("y"), -1);
                    if (x < 0 || y < 0) return err("bad_args", "need x,y or ref");
                }
                if (display < 0) display = 0;
                if (!beforeDisplayUse(display)) return err("display_not_interactive", "display " + display + " is not interactive");
                touchDisplay(display);
                boolean verify = boolOf(req.get("verify"), false);
                boolean waitChange = boolOf(req.get("wait_change"), false);
                boolean waitStable = boolOf(req.get("wait_stable"), false);
                int waitTimeout = intOf(req.get("wait_timeout"), 4000);
                int stableTimeout = intOf(req.get("stable_timeout"), 1500);
                int quietMs = intOf(req.get("quiet"), 120);
                int intervalMs = intOf(req.get("interval"), 60);
                int needSamples = intOf(req.get("samples"), 2);
                int changeTimeout = intOf(req.get("change_timeout"), 600);
                String beforeHash = (verify || waitChange || waitStable) ? readTree(1, false, display).hash : null;
                int hold = intOf(req.get("hold"), 0);
                long ms = tapAt(x, y, hold, display);
                if (ms < 0) return err("inject_failed", "injectInputEvent returned false");
                String vf = waitStable ? waitStableAfterAction(display, beforeHash, changeTimeout, stableTimeout, quietMs, intervalMs, needSamples)
                    : waitAfterAction(display, beforeHash, verify, waitChange, waitTimeout);
                return "{\"ok\":true,\"cmd\":\"tap\",\"x\":" + x + ",\"y\":" + y + ",\"display\":" + display + ",\"hold_ms\":" + hold + ",\"inject_ms\":" + ms + vf + "}";
            }
            if ("swipe".equals(cmd)) {
                int x1 = intOf(req.get("x1"), -1), y1 = intOf(req.get("y1"), -1);
                int x2 = intOf(req.get("x2"), -1), y2 = intOf(req.get("y2"), -1);
                int ms = intOf(req.get("ms"), 300);
                if (x1 < 0 || y1 < 0 || x2 < 0 || y2 < 0) return err("bad_args", "need x1,y1,x2,y2");
                int display = intOf(req.get("display"), 0);
                if (!beforeDisplayUse(display)) return err("display_not_interactive", "display " + display + " is not interactive");
                touchDisplay(display);
                boolean verify = boolOf(req.get("verify"), false);
                boolean waitChange = boolOf(req.get("wait_change"), false);
                boolean waitStable = boolOf(req.get("wait_stable"), false);
                int waitTimeout = intOf(req.get("wait_timeout"), 4000);
                int stableTimeout = intOf(req.get("stable_timeout"), 1500);
                int quietMs = intOf(req.get("quiet"), 120);
                int intervalMs = intOf(req.get("interval"), 60);
                int needSamples = intOf(req.get("samples"), 2);
                int changeTimeout = intOf(req.get("change_timeout"), 600);
                String beforeHash = (verify || waitChange || waitStable) ? readTree(1, false, display).hash : null;
                long took = swipeAt(x1, y1, x2, y2, ms, display);
                if (took < 0) return err("inject_failed", "injectInputEvent returned false");
                String vf = waitStable ? waitStableAfterAction(display, beforeHash, changeTimeout, stableTimeout, quietMs, intervalMs, needSamples)
                    : waitAfterAction(display, beforeHash, verify, waitChange, waitTimeout);
                return "{\"ok\":true,\"cmd\":\"swipe\",\"display\":" + display + ",\"inject_ms\":" + took + vf + "}";
            }
            if ("key".equals(cmd)) {
                String name = str(req.get("name"));
                int code = intOf(req.get("code"), -1);
                int display = intOf(req.get("display"), 0);
                if (name != null) {
                    String n = name.toLowerCase();
                    if (display == 0 && n.equals("back")) { boolean ok = automation.performGlobalAction(1); return "{\"ok\":" + ok + ",\"cmd\":\"key\",\"name\":\"back\"}"; }
                    if (display == 0 && n.equals("home")) { boolean ok = automation.performGlobalAction(2); return "{\"ok\":" + ok + ",\"cmd\":\"key\",\"name\":\"home\"}"; }
                    if (display == 0 && n.equals("recents")) { boolean ok = automation.performGlobalAction(3); return "{\"ok\":" + ok + ",\"cmd\":\"key\",\"name\":\"recents\"}"; }
                    if (n.equals("back")) code = 4;
                    else if (n.equals("home")) code = 3;
                    else if (n.equals("recents")) code = 187;
                    else if (n.equals("enter")) code = 66;
                    else if (n.equals("tab")) code = 61;
                    else if (n.equals("delete") || n.equals("del")) code = 67;
                    else if (n.equals("escape") || n.equals("esc")) code = 111;
                    else if (n.equals("up")) code = 19;
                    else if (n.equals("down")) code = 20;
                    else if (n.equals("left")) code = 21;
                    else if (n.equals("right")) code = 22;
                    else if (n.equals("space")) code = 62;
                    else if (n.equals("paste")) code = 279;
                    else if (n.equals("wakeup")) code = 224;
                    else if (n.equals("sleep")) code = 223;
                    else return err("bad_args", "unknown key name: " + name);
                }
                if (code < 0) return err("bad_args", "need key name or code");
                if (!beforeDisplayUse(display)) return err("display_not_interactive", "display " + display + " is not interactive");
                touchDisplay(display);
                boolean verify = boolOf(req.get("verify"), false);
                boolean waitChange = boolOf(req.get("wait_change"), false);
                boolean waitStable = boolOf(req.get("wait_stable"), false);
                int waitTimeout = intOf(req.get("wait_timeout"), 4000);
                int stableTimeout = intOf(req.get("stable_timeout"), 1500);
                int quietMs = intOf(req.get("quiet"), 120);
                int intervalMs = intOf(req.get("interval"), 60);
                int needSamples = intOf(req.get("samples"), 2);
                int changeTimeout = intOf(req.get("change_timeout"), 600);
                String beforeHash = (verify || waitChange || waitStable) ? readTree(1, false, display).hash : null;
                boolean ok = injectKeyCode(code, display);
                if (!ok) return err("inject_failed", "injectInputEvent returned false");
                String vf = waitStable ? waitStableAfterAction(display, beforeHash, changeTimeout, stableTimeout, quietMs, intervalMs, needSamples)
                    : waitAfterAction(display, beforeHash, verify, waitChange, waitTimeout);
                return "{\"ok\":true,\"cmd\":\"key\",\"code\":" + code + ",\"display\":" + display + ",\"inject_ms\":" + (SystemClock.uptimeMillis() - t0) + vf + "}";
            }
            if ("text".equals(cmd)) {
                String text = str(req.get("text"));
                if (text == null) text = "";
                String ref = str(req.get("ref"));
                int display = intOf(req.get("display"), 0);
                AccessibilityNodeInfo target = null;
                if (ref != null && !ref.isEmpty()) {
                    Elem e = refs.get(ref);
                    if (e == null) return err("ref_not_found", "no such ref: " + ref);
                    target = e.node;
                    display = e.display;
                } else {
                    target = findFocusedEditable(display);
                }
                boolean ok = false;
                String method = "";
                touchDisplay(display);
                if (target != null) { ok = setText(target, text); method = "ACTION_SET_TEXT"; }
                if (!ok) {
                    boolean ascii = true;
                    for (int i = 0; i < text.length(); i++) if (text.charAt(i) > 127) { ascii = false; break; }
                    if (ascii) { ok = injectAscii(text, display); method = "keyevents"; }
                }
                if (!ok) { ok = pasteText(text, display); method = "clipboard_paste"; }
                if (!ok) return err("text_failed", "no focused editable node; pass ref=@eN of an input element");
                return "{\"ok\":true,\"cmd\":\"text\",\"method\":\"" + method + "\",\"chars\":" + text.length() + ",\"ms\":" + (SystemClock.uptimeMillis() - t0) + "}";
            }
            if ("launch".equals(cmd)) {
                String pkg = str(req.get("package"));
                if (pkg == null || pkg.isEmpty()) return err("bad_args", "need package");
                int display = intOf(req.get("display"), 0);
                touchDisplay(display);
                String r = launchOnDisplay(pkg, display);
                if (r.contains("\"ok\":true")) {
                    if (display != 0) displayPkg.put(display, pkg);
                    r = r.substring(0, r.length() - 1) + ",\"ms\":" + (SystemClock.uptimeMillis() - t0) + "}";
                }
                return r;
            }
            if ("screenshot".equals(cmd)) {
                String path = str(req.get("path"));
                if (path == null || path.isEmpty()) path = "/data/local/tmp/andcli/shot.png";
                int display = intOf(req.get("display"), 0);
                touchDisplay(display);
                long ts = SystemClock.uptimeMillis();
                Bitmap bmp = null;
                if (display != 0) {
                    VDisplay v = vdisplays.get(display);
                    if (v == null) return err("not_found", "no such virtual display: " + display);
                    long dl = SystemClock.uptimeMillis() + 1500;
                    while (v.latest == null && SystemClock.uptimeMillis() < dl) sleep(30);
                    synchronized (v) {
                        if (v.latest != null) bmp = v.latest.copy(Bitmap.Config.ARGB_8888, false);
                    }
                } else {
                    bmp = automation.takeScreenshot();
                }
                long ts2 = SystemClock.uptimeMillis();
                if (bmp == null) return err("screenshot_failed", "no frame available");
                File f = new File(path);
                if (f.getParentFile() != null) f.getParentFile().mkdirs();
                FileOutputStream fos = new FileOutputStream(f);
                bmp.compress(Bitmap.CompressFormat.PNG, 100, fos);
                fos.close();
                try { f.setReadable(true, false); } catch (Throwable ignored) {}
                int w = bmp.getWidth(), h = bmp.getHeight();
                bmp.recycle();
                long ts3 = SystemClock.uptimeMillis();
                return "{\"ok\":true,\"cmd\":\"screenshot\",\"path\":" + q(path) + ",\"width\":" + w + ",\"height\":" + h
                    + ",\"shot_ms\":" + (ts2 - ts) + ",\"save_ms\":" + (ts3 - ts2) + "}";
            }
            if ("ocr".equals(cmd)) {
                return ocrCmd(req, t0);
            }
            if ("wait".equals(cmd)) {
                return waitCmd(req, t0);
            }
            if ("sh".equals(cmd)) {
                String c = str(req.get("cmdline"));
                if (c == null) c = str(req.get("sh"));
                if (c == null || c.isEmpty()) return err("bad_args", "need cmdline");
                String out = execShell(c);
                return "{\"ok\":true,\"cmd\":\"sh\",\"output\":" + q(trim(out, 8000)) + ",\"ms\":" + (SystemClock.uptimeMillis() - t0) + "}";
            }
            if ("clipboard".equals(cmd)) {
                String action = str(req.get("action"));
                if (action == null) action = "get";
                Context cc = shellContext;
                if (cc == null) {
                    try { cc = makeShellContext(Looper.getMainLooper()); } catch (Throwable ignored) {}
                }
                if (cc == null) return err("clipboard_unavailable", "no shell context");
                try {
                    // Use the clipboard binder directly with package com.android.shell (uid 2000 has
                    // READ_CLIPBOARD_IN_BACKGROUND granted). ContextWrapper.getSystemService would
                    // bind to the system ContextImpl (package "android", uid 2000) and fail checkPackage.
                    Class<?> smc = Class.forName("android.os.ServiceManager");
                    android.os.IBinder b = (android.os.IBinder) smc.getMethod("getService", String.class).invoke(null, "clipboard");
                    if (b == null) return err("clipboard_unavailable", "no clipboard service");
                    Object iclip = Class.forName("android.content.IClipboard$Stub")
                            .getMethod("asInterface", android.os.IBinder.class).invoke(null, b);
                    int userId = android.os.Process.myUid() / 100000;
                    String pkg = "com.android.shell";
                    if ("set".equals(action)) {
                        String text = str(req.get("text"));
                        if (text == null) text = "";
                        android.content.ClipData clip = android.content.ClipData.newPlainText("andcli", text);
                        iclip.getClass().getMethod("setPrimaryClip", android.content.ClipData.class, String.class, String.class, int.class, int.class)
                                .invoke(iclip, clip, pkg, null, userId, 0);
                        return "{\"ok\":true,\"cmd\":\"clipboard\",\"action\":\"set\",\"length\":" + text.length() + "}";
                    }
                    if ("clear".equals(action)) {
                        iclip.getClass().getMethod("clearPrimaryClip", String.class, String.class, int.class, int.class)
                                .invoke(iclip, pkg, null, userId, 0);
                        return "{\"ok\":true,\"cmd\":\"clipboard\",\"action\":\"clear\"}";
                    }
                    android.content.ClipData cd = (android.content.ClipData) iclip.getClass()
                            .getMethod("getPrimaryClip", String.class, String.class, int.class, int.class)
                            .invoke(iclip, pkg, null, userId, 0);
                    if (cd == null || cd.getItemCount() == 0) {
                        return "{\"ok\":true,\"cmd\":\"clipboard\",\"text\":null,\"empty\":true,\"length\":0}";
                    }
                    android.content.ClipData.Item it = cd.getItemAt(0);
                    CharSequence cs = it.getText();
                    if (cs == null && it.getUri() != null) cs = it.getUri().toString();
                    if (cs == null && it.getIntent() != null) {
                        try { cs = it.getIntent().toUri(0); } catch (Throwable ignored) {}
                    }
                    String text = cs == null ? null : cs.toString();
                    String mime = "";
                    try {
                        if (cd.getDescription() != null && cd.getDescription().getMimeTypeCount() > 0) {
                            mime = cd.getDescription().getMimeType(0);
                        }
                    } catch (Throwable ignored) {}
                    return "{\"ok\":true,\"cmd\":\"clipboard\",\"text\":"
                            + (text == null ? "null" : q(text))
                            + ",\"mime\":" + q(mime)
                            + ",\"length\":" + (text == null ? 0 : text.length()) + "}";
                } catch (Throwable e) {
                    Throwable cause = e;
                    while (cause.getCause() != null) cause = cause.getCause();
                    return err("clipboard_failed", String.valueOf(cause));
                }
            }
            if ("stop".equals(cmd)) {
                destroyAllVDisplays();
                hideOverlayQuiet();
                keepAwakeMode = "off";
                updateKeepLock();
                running = false;
                return "{\"ok\":true,\"cmd\":\"stop\"}";
            }
            return err("unknown_cmd", "unknown cmd: " + cmd);
        } catch (Throwable t) {
            return err("exception", t.toString());
        }
    }

    static String waitCmd(Map<String, Object> req, long t0) {
        int display = intOf(req.get("display"), 0);
        String text = str(req.get("text"));
        String gone = str(req.get("gone"));
        boolean change = boolOf(req.get("change"), false);
        boolean idle = boolOf(req.get("idle"), false);
        boolean stable = boolOf(req.get("stable"), false);
        int timeout = intOf(req.get("timeout"), 5000);
        boolean hasQuiet = req.containsKey("quiet");
        int quietMs = intOf(req.get("quiet"), 300);
        int poll = intOf(req.get("poll"), 40);
        long deadline = t0 + timeout;
        touchDisplay(display);
        String baselineHash = null;
        if (stable) {
            int stableQuiet = intOf(req.get("quiet"), 120);
            int intervalMs = intOf(req.get("interval"), 60);
            int needSamples = intOf(req.get("samples"), 2);
            StableResult sr = awaitStable(display, timeout, stableQuiet, intervalMs, needSamples, null);
            return "{\"ok\":true,\"cmd\":\"wait\",\"display\":" + display + ",\"app_window\":" + jbool(sr.appWindow)
                + ",\"stable\":" + jbool(sr.stable)
                + ",\"stable_ms\":" + sr.ms + ",\"quiet_ms\":" + sr.quietMs + ",\"stable_samples\":" + sr.samples
                + ",\"hash\":" + q(sr.hash == null ? "" : sr.hash) + "}";
        }
        if (change) {
            TreeResult base = readTree(1, false, display);
            baselineHash = base.hash;
        } else if (!idle && text == null && gone == null) {
            return err("bad_args", "wait needs one of: change, text, gone, idle, stable");
        }
        boolean met = false;
        int checks = 0;
        long lastEc = eventCount;
        long lastCheck = SystemClock.uptimeMillis();
        boolean firstCheck = true;
        while (SystemClock.uptimeMillis() < deadline) {
            long now = SystemClock.uptimeMillis();
            if (idle) {
                checks++;
                long age = lastEventAt == 0 ? 1000000 : now - lastEventAt;
                if (age >= quietMs) { met = true; break; }
            } else {
                boolean eventDue = eventCount != lastEc;
                long period = change ? 250 : 300;
                boolean periodicDue = now - lastCheck >= period;
                boolean throttleOk = now - lastCheck >= 60 || firstCheck;
                if ((eventDue || periodicDue) && throttleOk) {
                    lastEc = eventCount;
                    lastCheck = now;
                    firstCheck = false;
                    checks++;
                    TreeResult cur = readTree(1, text != null || gone != null, display);
                    if (change) {
                        if (!cur.hash.equals(baselineHash)) {
                            if (!hasQuiet) { met = true; break; }
                            long age = lastEventAt == 0 ? 1000000 : now - lastEventAt;
                            if (age >= quietMs) { met = true; break; }
                        }
                    } else if (text != null) {
                        if (containsText(cur, text)) { met = true; break; }
                    } else if (gone != null) {
                        if (!containsText(cur, gone)) { met = true; break; }
                    }
                }
            }
            sleep(poll);
        }
        long elapsed = SystemClock.uptimeMillis() - t0;
        return "{\"ok\":true,\"cmd\":\"wait\",\"display\":" + display + ",\"met\":" + jbool(met) + ",\"elapsed_ms\":" + elapsed + ",\"checks\":" + checks + "}";
    }

    static boolean containsText(TreeResult tr, String needle) {
        if (tr.texts == null) return false;
        String n = needle.toLowerCase();
        for (String t : tr.texts) if (t != null && t.toLowerCase().contains(n)) return true;
        return false;
    }

    static String execShell(String cmd) {
        try {
            Process p = Runtime.getRuntime().exec(new String[]{"/system/bin/sh", "-c", cmd});
            BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = r.readLine()) != null) sb.append(line).append('\n');
            BufferedReader er = new BufferedReader(new InputStreamReader(p.getErrorStream(), StandardCharsets.UTF_8));
            while ((line = er.readLine()) != null) sb.append(line).append('\n');
            p.waitFor();
            return sb.toString();
        } catch (Throwable t) { return "error: " + t; }
    }

    static String trim(String s, int max) {
        if (s == null) return "";
        s = s.trim();
        return s.length() <= max ? s : s.substring(0, max) + "...";
    }
    static String str(Object o) { return o == null ? null : o.toString(); }
    static int intOf(Object o, int def) {
        if (o == null) return def;
        try { return o instanceof Number ? ((Number) o).intValue() : Integer.parseInt(o.toString()); } catch (Throwable t) { return def; }
    }
    static boolean boolOf(Object o, boolean def) {
        if (o == null) return def;
        if (o instanceof Boolean) return (Boolean) o;
        String s = o.toString();
        return s.equals("1") || s.equalsIgnoreCase("true");
    }
    static String err(String code, String msg) { return "{\"ok\":false,\"code\":" + q(code) + ",\"error\":" + q(msg) + "}"; }

    // minimal JSON object parser for flat request objects
    static Map<String, Object> parseFlatJson(String line) {
        Map<String, Object> m = new HashMap<>();
        line = line.trim();
        if (!line.startsWith("{")) return m;
        int i = 1, n = line.length();
        while (i < n) {
            while (i < n && (line.charAt(i) == ' ' || line.charAt(i) == ',')) i++;
            if (i >= n || line.charAt(i) == '}') break;
            if (line.charAt(i) != '"') break;
            StringBuilder key = new StringBuilder();
            i = readStr(line, i + 1, key);
            while (i < n && line.charAt(i) != ':') i++;
            i++;
            while (i < n && line.charAt(i) == ' ') i++;
            Object val;
            if (i < n && line.charAt(i) == '"') {
                StringBuilder v = new StringBuilder();
                i = readStr(line, i + 1, v);
                val = v.toString();
            } else if (i < n && line.startsWith("true", i)) { val = Boolean.TRUE; i += 4; }
            else if (i < n && line.startsWith("false", i)) { val = Boolean.FALSE; i += 5; }
            else if (i < n && line.startsWith("null", i)) { val = null; i += 4; }
            else {
                int st = i;
                while (i < n && line.charAt(i) != ',' && line.charAt(i) != '}') i++;
                String num = line.substring(st, i).trim();
                try { val = num.contains(".") ? (Object) Double.parseDouble(num) : (Object) Long.parseLong(num); }
                catch (Throwable t) { val = num; }
            }
            m.put(key.toString(), val);
        }
        return m;
    }
    static int readStr(String s, int i, StringBuilder out) {
        while (i < s.length()) {
            char c = s.charAt(i);
            if (c == '"') return i + 1;
            if (c == '\\' && i + 1 < s.length()) {
                char e = s.charAt(i + 1);
                switch (e) {
                    case 'n': out.append('\n'); break;
                    case 'r': out.append('\r'); break;
                    case 't': out.append('\t'); break;
                    case '"': out.append('"'); break;
                    case '\\': out.append('\\'); break;
                    case 'u':
                        if (i + 5 < s.length()) {
                            out.append((char) Integer.parseInt(s.substring(i + 2, i + 6), 16));
                            i += 4;
                        }
                        break;
                    default: out.append(e);
                }
                i += 2;
            } else { out.append(c); i++; }
        }
        return i;
    }

    static void initAuthToken() {
        try {
            File f = new File(TOKEN_FILE);
            if (f.exists() && f.canRead()) {
                String t = new String(java.nio.file.Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8).trim();
                if (!t.isEmpty()) { authToken = t; return; }
            }
        } catch (Throwable ignored) {}
        try {
            byte[] b = new byte[16];
            new java.security.SecureRandom().nextBytes(b);
            StringBuilder sb = new StringBuilder();
            for (byte x : b) sb.append(String.format("%02x", x));
            String t = sb.toString();
            File f = new File(TOKEN_FILE);
            File parent = f.getParentFile();
            if (parent != null) parent.mkdirs();
            FileOutputStream fos = new FileOutputStream(f, false);
            fos.write(t.getBytes(StandardCharsets.UTF_8));
            fos.close();
            try { f.setReadable(true, false); } catch (Throwable ignored) {}
            authToken = t;
        } catch (Throwable ignored) {}
    }

    public static void main(String[] args) throws Exception {
        Thread.setDefaultUncaughtExceptionHandler(new Thread.UncaughtExceptionHandler() {
            @Override public void uncaughtException(Thread t, Throwable e) {
                try { System.err.println("andcli crash in thread " + t.getName() + ": " + e); e.printStackTrace(System.err); } catch (Throwable ignored) {}
            }
        });
        long idleMs = 120000L;
        String envIdle = System.getenv("ANDCLI_DAEMON_IDLE_MS");
        if (envIdle != null && !envIdle.isEmpty()) {
            try { idleMs = Long.parseLong(envIdle.trim()); } catch (Throwable ignored) {}
        }
        if (args != null) {
            for (int i = 0; i < args.length; i++) {
                if (("--idle-timeout-ms".equals(args[i]) || "--idle-timeout".equals(args[i])) && i + 1 < args.length) {
                    try { idleMs = Long.parseLong(args[i + 1]); } catch (Throwable ignored) {}
                }
            }
        }
        daemonIdleTimeoutMs = Math.max(0L, idleMs);
        lastActivityAt = android.os.SystemClock.uptimeMillis();
        setupAutomation();
        initAuthToken();
        Runtime.getRuntime().addShutdownHook(new Thread(new Runnable() {
            @Override public void run() {
                try { destroyAllVDisplays(); } catch (Throwable ignored) {}
                try { removeOverlayInternal(); } catch (Throwable ignored) {}
            }
        }));
        final ServerSocket ss = new ServerSocket(PORT, 16, InetAddress.getByName("127.0.0.1"));
        ss.setReuseAddress(true);
        daemonServerSocket = ss;
        System.out.println("andcli daemon listening on 127.0.0.1:" + PORT + " (idle_timeout_ms=" + daemonIdleTimeoutMs + ")");
        System.out.flush();
        // Idle monitor: exit when no client request, overlay, virtual display or keep-awake is active.
        Thread idleThread = new Thread(new Runnable() {
            @Override public void run() {
                while (running) {
                    try { Thread.sleep(1000); } catch (Throwable ignored) {}
                    if (!running) break;
                    boolean exit = false;
                    synchronized (idleLock) {
                        if (daemonIdleTimeoutMs <= 0 || handlingRequest) continue;
                        long now = android.os.SystemClock.uptimeMillis();
                        boolean active = overlayShown || !vdisplays.isEmpty()
                            || (keepLock != null && keepLock.isHeld());
                        if (!active && now - lastActivityAt >= daemonIdleTimeoutMs) exit = true;
                    }
                    if (exit) {
                        running = false;
                        System.out.println("andcli daemon idle timeout (" + daemonIdleTimeoutMs + "ms), exiting");
                        System.out.flush();
                        try { ss.close(); } catch (Throwable ignored) {}
                        try { Thread.sleep(80); } catch (Throwable ignored) {}
                        System.exit(0);
                        break;
                    }
                }
            }
        }, "andcli-idle-monitor");
        idleThread.setDaemon(true);
        idleThread.start();
        while (running) {
            final Socket s;
            try { s = ss.accept(); } catch (Throwable t) { if (!running) break; continue; }
            synchronized (idleLock) { handlingRequest = true; }
            boolean authorized = false;
            try {
                s.setTcpNoDelay(true);
                BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
                PrintWriter out = new PrintWriter(new OutputStreamWriter(s.getOutputStream(), StandardCharsets.UTF_8), true);
                String line = in.readLine();
                if (line != null) {
                    Map<String, Object> req = parseFlatJson(line);
                    String resp;
                    String tok = str(req.get("token"));
                    if (!authToken.isEmpty() && (tok == null || !tok.equals(authToken))) {
                        resp = err("unauthorized", "missing or invalid token (read /data/local/tmp/andcli/token)");
                    } else {
                        authorized = true;
                        resp = handle(req);
                    }
                    out.println(resp);
                    out.flush();
                }
            } catch (Throwable t) {
                // ignore client error
            } finally {
                synchronized (idleLock) {
                    handlingRequest = false;
                    if (authorized) lastActivityAt = android.os.SystemClock.uptimeMillis();
                }
                try { s.close(); } catch (Throwable ignored) {}
            }
        }
        try { ss.close(); } catch (Throwable ignored) {}
        System.exit(0);
    }
}

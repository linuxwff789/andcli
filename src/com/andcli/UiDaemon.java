package com.andcli;

import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.UiAutomation;
import android.content.AttributionSource;
import android.content.Context;
import android.content.ContextWrapper;
import android.graphics.Bitmap;
import android.graphics.Rect;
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
    static volatile boolean running = true;
    static long snapshotSeq = 0;
    static final LinkedHashMap<String, Elem> refs = new LinkedHashMap<>();
    static int screenW = 1080, screenH = 2400;

    static class Elem {
        String ref, role, label, desc, rid, cls, hint;
        int x1, y1, x2, y2;
        boolean clickable, longClickable, editable, scrollable, checkable, checked, focused, enabled, secret;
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
                lastEventAt = SystemClock.uptimeMillis();
                eventCount++;
            }
        });
        automation = a;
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
        int nodeCount = 0;
        boolean truncated = false;
        final int maxElems;
        Builder(int maxElems) { this.maxElems = maxElems; }

        void mix(String s) {
            if (s == null) return;
            for (int i = 0; i < s.length(); i++) { hash ^= s.charAt(i); hash *= 0x100000001b3L; }
        }
        void mixInt(int v) { hash ^= v; hash *= 0x100000001b3L; }

        void visit(AccessibilityNodeInfo n, int depth, List<String> texts, boolean[] hasApp) {
            if (n == null || depth > 80 || nodeCount > 6000) { truncated = true; return; }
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
                String key = role + "|" + label + "|" + r.left + "," + r.top + "," + r.right + "," + r.bottom;
                if (seen.add(key) && elems.size() < maxElems) {
                    Elem e = new Elem();
                    e.ref = "@e" + (elems.size() + 1);
                    e.role = role; e.label = label; e.desc = n.getContentDescription() == null ? "" : n.getContentDescription().toString();
                    e.rid = rid == null ? "" : rid; e.cls = cls;
                    try { CharSequence h = n.getHintText(); e.hint = h == null ? "" : h.toString(); } catch (Throwable t) { e.hint = ""; }
                    e.x1 = r.left; e.y1 = r.top; e.x2 = r.right; e.y2 = r.bottom;
                    e.clickable = clickable; e.longClickable = longClickable; e.editable = editable; e.scrollable = scrollable;
                    e.checkable = checkable; e.checked = checked; e.focused = focused; e.enabled = enabled; e.secret = secret;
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

    static TreeResult readTree(int maxElems, boolean includeTexts) {
        TreeResult tr = new TreeResult();
        long t0 = SystemClock.uptimeMillis();
        Builder b = new Builder(maxElems);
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
            long t2 = SystemClock.uptimeMillis();
            tr.treeMs = t2 - t1;
            // build JSON
            StringBuilder sb = new StringBuilder(16384);
            sb.append("{\"ok\":true,\"cmd\":\"observe\",\"snapshot\":").append(snapshotSeq + 1);
            sb.append(",\"ts\":").append(System.currentTimeMillis());
            sb.append(",\"display\":0,\"screen\":{\"width\":").append(screenW).append(",\"height\":").append(screenH).append("}");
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

    static boolean inject(InputEvent ev, boolean sync) {
        try { return automation.injectInputEvent(ev, sync); }
        catch (Throwable t) { return false; }
    }

    static long tapAt(int x, int y, int holdMs) {
        long t0 = SystemClock.uptimeMillis();
        long down = SystemClock.uptimeMillis();
        MotionEvent e1 = MotionEvent.obtain(down, down, MotionEvent.ACTION_DOWN, x, y, 0);
        boolean ok = inject(e1, true); e1.recycle();
        if (holdMs > 0) sleep(holdMs);
        long up = SystemClock.uptimeMillis();
        MotionEvent e2 = MotionEvent.obtain(down, up, MotionEvent.ACTION_UP, x, y, 0);
        ok = inject(e2, true) && ok; e2.recycle();
        return ok ? SystemClock.uptimeMillis() - t0 : -1;
    }

    static long swipeAt(int x1, int y1, int x2, int y2, int durationMs) {
        long t0 = SystemClock.uptimeMillis();
        long down = t0;
        MotionEvent d = MotionEvent.obtain(down, down, MotionEvent.ACTION_DOWN, x1, y1, 0);
        boolean ok = inject(d, true); d.recycle();
        int steps = Math.max(2, durationMs / 16);
        for (int i = 1; i <= steps; i++) {
            float f = i / (float) steps;
            int x = Math.round(x1 + (x2 - x1) * f);
            int y = Math.round(y1 + (y2 - y1) * f);
            long now = SystemClock.uptimeMillis();
            long target = down + (long) (durationMs * f);
            if (target > now) sleep(target - now);
            MotionEvent m = MotionEvent.obtain(down, SystemClock.uptimeMillis(), MotionEvent.ACTION_MOVE, x, y, 0);
            inject(m, false); m.recycle();
        }
        long up = Math.max(SystemClock.uptimeMillis(), down + durationMs);
        MotionEvent u = MotionEvent.obtain(down, up, MotionEvent.ACTION_UP, x2, y2, 0);
        ok = inject(u, true) && ok; u.recycle();
        return ok ? SystemClock.uptimeMillis() - t0 : -1;
    }

    static boolean injectKeyCode(int code) {
        long t = SystemClock.uptimeMillis();
        KeyEvent d = new KeyEvent(t, t, KeyEvent.ACTION_DOWN, code, 0);
        boolean ok = inject(d, true);
        KeyEvent u = new KeyEvent(t, SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, code, 0);
        ok = inject(u, true) && ok;
        return ok;
    }

    static boolean injectAscii(String text) {
        KeyCharacterMap map = KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD);
        char[] chars = text.toCharArray();
        KeyEvent[] evs = map.getEvents(chars);
        if (evs == null) return false;
        boolean ok = true;
        for (KeyEvent e : evs) {
            ok = inject(e, true) && ok;
        }
        return ok;
    }

    static AccessibilityNodeInfo findFocusedEditable() {
        try {
            SparseArray<List<AccessibilityWindowInfo>> all = automation.getWindowsOnAllDisplays();
            for (int di = 0; di < all.size(); di++) {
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
                    + ",\"event_count\":" + eventCount + ",\"last_event_age_ms\":" + (lastEventAt == 0 ? -1 : now - lastEventAt) + "}";
            }
            if ("observe".equals(cmd)) {
                int max = intOf(req.get("max"), 250);
                boolean texts = boolOf(req.get("texts"), false);
                return readTree(max, texts).json;
            }
            if ("tap".equals(cmd)) {
                int x, y;
                String ref = str(req.get("ref"));
                if (ref != null && !ref.isEmpty()) {
                    Elem e = refs.get(ref);
                    if (e == null) return err("ref_not_found", "no such ref: " + ref + " (call observe first)");
                    x = e.centerX(); y = e.centerY();
                } else {
                    x = intOf(req.get("x"), -1); y = intOf(req.get("y"), -1);
                    if (x < 0 || y < 0) return err("bad_args", "need x,y or ref");
                }
                int hold = intOf(req.get("hold"), 0);
                long ms = tapAt(x, y, hold);
                if (ms < 0) return err("inject_failed", "injectInputEvent returned false");
                return "{\"ok\":true,\"cmd\":\"tap\",\"x\":" + x + ",\"y\":" + y + ",\"hold_ms\":" + hold + ",\"inject_ms\":" + ms + "}";
            }
            if ("swipe".equals(cmd)) {
                int x1 = intOf(req.get("x1"), -1), y1 = intOf(req.get("y1"), -1);
                int x2 = intOf(req.get("x2"), -1), y2 = intOf(req.get("y2"), -1);
                int ms = intOf(req.get("ms"), 300);
                if (x1 < 0 || y1 < 0 || x2 < 0 || y2 < 0) return err("bad_args", "need x1,y1,x2,y2");
                long took = swipeAt(x1, y1, x2, y2, ms);
                if (took < 0) return err("inject_failed", "injectInputEvent returned false");
                return "{\"ok\":true,\"cmd\":\"swipe\",\"inject_ms\":" + took + "}";
            }
            if ("key".equals(cmd)) {
                String name = str(req.get("name"));
                int code = intOf(req.get("code"), -1);
                if (name != null) {
                    String n = name.toLowerCase();
                    if (n.equals("back")) { boolean ok = automation.performGlobalAction(1); return "{\"ok\":" + ok + ",\"cmd\":\"key\",\"name\":\"back\"}"; }
                    if (n.equals("home")) { boolean ok = automation.performGlobalAction(2); return "{\"ok\":" + ok + ",\"cmd\":\"key\",\"name\":\"home\"}"; }
                    if (n.equals("recents")) { boolean ok = automation.performGlobalAction(3); return "{\"ok\":" + ok + ",\"cmd\":\"key\",\"name\":\"recents\"}"; }
                    if (n.equals("enter")) code = 66;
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
                boolean ok = injectKeyCode(code);
                if (!ok) return err("inject_failed", "injectInputEvent returned false");
                return "{\"ok\":true,\"cmd\":\"key\",\"code\":" + code + ",\"inject_ms\":" + (SystemClock.uptimeMillis() - t0) + "}";
            }
            if ("text".equals(cmd)) {
                String text = str(req.get("text"));
                if (text == null) text = "";
                String ref = str(req.get("ref"));
                AccessibilityNodeInfo target = null;
                if (ref != null && !ref.isEmpty()) {
                    Elem e = refs.get(ref);
                    if (e == null) return err("ref_not_found", "no such ref: " + ref);
                    target = e.node;
                } else {
                    target = findFocusedEditable();
                }
                boolean ok = false;
                String method = "";
                if (target != null) { ok = setText(target, text); method = "ACTION_SET_TEXT"; }
                if (!ok) {
                    boolean ascii = true;
                    for (int i = 0; i < text.length(); i++) if (text.charAt(i) > 127) { ascii = false; break; }
                    if (ascii) { ok = injectAscii(text); method = "keyevents"; }
                }
                if (!ok) return err("text_failed", "no focused editable node and non-ASCII; pass ref=@eN of an input element");
                return "{\"ok\":true,\"cmd\":\"text\",\"method\":\"" + method + "\",\"chars\":" + text.length() + ",\"ms\":" + (SystemClock.uptimeMillis() - t0) + "}";
            }
            if ("launch".equals(cmd)) {
                String pkg = str(req.get("package"));
                if (pkg == null || pkg.isEmpty()) return err("bad_args", "need package");
                String out = execShell("monkey -p " + pkg + " -c android.intent.category.LAUNCHER 1 2>&1");
                return "{\"ok\":true,\"cmd\":\"launch\",\"package\":" + q(pkg) + ",\"ms\":" + (SystemClock.uptimeMillis() - t0) + ",\"output\":" + q(trim(out, 300)) + "}";
            }
            if ("screenshot".equals(cmd)) {
                String path = str(req.get("path"));
                if (path == null || path.isEmpty()) path = "/data/local/tmp/andcli/shot.png";
                long ts = SystemClock.uptimeMillis();
                Bitmap bmp = automation.takeScreenshot();
                long ts2 = SystemClock.uptimeMillis();
                if (bmp == null) return err("screenshot_failed", "takeScreenshot returned null");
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
            if ("stop".equals(cmd)) {
                running = false;
                return "{\"ok\":true,\"cmd\":\"stop\"}";
            }
            return err("unknown_cmd", "unknown cmd: " + cmd);
        } catch (Throwable t) {
            return err("exception", t.toString());
        }
    }

    static String waitCmd(Map<String, Object> req, long t0) {
        String text = str(req.get("text"));
        String gone = str(req.get("gone"));
        boolean change = boolOf(req.get("change"), false);
        boolean idle = boolOf(req.get("idle"), false);
        int timeout = intOf(req.get("timeout"), 5000);
        int quietMs = intOf(req.get("quiet"), 300);
        int poll = intOf(req.get("poll"), 60);
        long deadline = t0 + timeout;
        String baselineHash = null;
        if (change) {
            TreeResult base = readTree(1, false);
            baselineHash = base.hash;
        }
        boolean met = false;
        int checks = 0;
        while (SystemClock.uptimeMillis() < deadline) {
            checks++;
            if (idle) {
                long age = lastEventAt == 0 ? 1000000 : SystemClock.uptimeMillis() - lastEventAt;
                if (age >= quietMs) { met = true; break; }
            } else if (change) {
                TreeResult cur = readTree(1, false);
                if (!cur.hash.equals(baselineHash)) {
                    long age = lastEventAt == 0 ? 1000000 : SystemClock.uptimeMillis() - lastEventAt;
                    if (age >= quietMs) { met = true; break; }
                }
            } else if (text != null) {
                TreeResult cur = readTree(1, true);
                if (containsText(cur, text)) { met = true; break; }
            } else if (gone != null) {
                TreeResult cur = readTree(1, true);
                if (!containsText(cur, gone)) { met = true; break; }
            } else {
                return err("bad_args", "wait needs one of: change, text, gone, idle");
            }
            sleep(poll);
        }
        long elapsed = SystemClock.uptimeMillis() - t0;
        return "{\"ok\":true,\"cmd\":\"wait\",\"met\":" + jbool(met) + ",\"elapsed_ms\":" + elapsed + ",\"checks\":" + checks + "}";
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

    public static void main(String[] args) throws Exception {
        setupAutomation();
        ServerSocket ss = new ServerSocket(PORT, 16, InetAddress.getByName("127.0.0.1"));
        ss.setReuseAddress(true);
        System.out.println("andcli daemon listening on 127.0.0.1:" + PORT);
        System.out.flush();
        while (running) {
            final Socket s;
            try { s = ss.accept(); } catch (Throwable t) { if (!running) break; continue; }
            try {
                s.setTcpNoDelay(true);
                BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
                PrintWriter out = new PrintWriter(new OutputStreamWriter(s.getOutputStream(), StandardCharsets.UTF_8), true);
                String line = in.readLine();
                if (line != null) {
                    Map<String, Object> req = parseFlatJson(line);
                    String resp = handle(req);
                    out.println(resp);
                    out.flush();
                }
            } catch (Throwable t) {
                // ignore client error
            } finally {
                try { s.close(); } catch (Throwable ignored) {}
            }
        }
        try { ss.close(); } catch (Throwable ignored) {}
        System.exit(0);
    }
}

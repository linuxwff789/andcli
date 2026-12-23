package com.andcli;

import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.provider.Settings;
import android.os.Bundle;
import android.text.InputType;
import android.util.TypedValue;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;

import org.json.JSONArray;
import org.json.JSONObject;
import rikka.shizuku.Shizuku;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

public class MainActivity extends AppCompatActivity {
    static final String PREFS = "andcli_settings";
    SharedPreferences prefs;
    RadioGroup closeGroup;
    RadioButton rbHide, rbDestroy, rbStop;
    RadioGroup modeGroup;
    RadioButton rbModeAuto, rbModeRoot, rbModeShizuku, rbModeAdb, rbModeShell;
    EditText etWidth, etX, etY, etOpacity;
    TextView summary;
    TextView statusView;
    TextView detectView;
    TextView envSummary;
    TextView tvVdSummary;
    LinearLayout vdListBox;
    boolean loadingFields = false;

    final Shizuku.OnRequestPermissionResultListener shizukuPermListener = new Shizuku.OnRequestPermissionResultListener() {
        @Override public void onRequestPermissionResult(final int requestCode, final int grantResult) {
            if (requestCode != ShizukuControl.REQUEST_CODE) return;
            runOnUiThread(new Runnable() { @Override public void run() {
                if (grantResult == PackageManager.PERMISSION_GRANTED) {
                    Toast.makeText(MainActivity.this, "Shizuku 已授权，开始启动 daemon…", Toast.LENGTH_SHORT).show();
                    startShizukuDaemon();
                } else {
                    Toast.makeText(MainActivity.this, "Shizuku 授权被拒绝", Toast.LENGTH_SHORT).show();
                }
            }});
        }
    };

    void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_SHORT).show(); }
    int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    TextView tv(String s, float sp) {
        TextView v = new TextView(this);
        v.setText(s);
        v.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        v.setTextColor(0xFF111111);
        return v;
    }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        try { Shizuku.addRequestPermissionResultListener(shizukuPermListener); } catch (Throwable ignored) {}
        buildUi();
        loadFields();
        refreshStatus();
        detectEnvironment();
    }

    @Override protected void onDestroy() {
        try { Shizuku.removeRequestPermissionResultListener(shizukuPermListener); } catch (Throwable ignored) {}
        super.onDestroy();
    }

    @Override protected void onResume() {
        super.onResume();
        if (prefs != null && closeGroup != null) {
            loadFields();
            refreshStatus();
            detectEnvironment();
        }
    }

    void buildUi() {
        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        sv.setBackgroundColor(0xFFF7F8FC);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(20), dp(16), dp(32));

        TextView title = tv("andcli", 30);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(0xFF1A1C1E);
        root.addView(title);
        TextView sub = tv("本地自动化控制台", 13);
        sub.setTextColor(0xFF5F6368);
        sub.setPadding(0, dp(2), 0, dp(16));
        root.addView(sub);

        // 当前状态
        LinearLayout sc = card(root, "当前状态");
        envSummary = tv("检测中…", 13);
        envSummary.setTextColor(0xFF1A1C1E);
        envSummary.setLineSpacing(dp(3), 1f);
        envSummary.setPadding(0, dp(8), 0, dp(2));
        sc.addView(envSummary);
        LinearLayout srow = new LinearLayout(this);
        srow.setOrientation(LinearLayout.HORIZONTAL);
        srow.setPadding(0, dp(12), 0, 0);
        Button bDetect = materialBtn("检测环境", false);
        Button bWizard = materialBtn("配置向导", true);
        addWeighted(srow, bDetect);
        addWeighted(srow, bWizard);
        sc.addView(srow);
        bDetect.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { detectEnvironment(true); }
        });
        bWizard.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { showWizard(); }
        });

        // 控制方式
        LinearLayout cc = card(root, "控制方式");
        modeGroup = new RadioGroup(this);
        modeGroup.setOrientation(RadioGroup.VERTICAL);
        rbModeAuto = mkRadio("自动（推荐）", 2001);
        rbModeRoot = mkRadio("Root · su", 2002);
        rbModeShizuku = mkRadio("Shizuku · 本 App 直接启动", 2003);
        rbModeAdb = mkRadio("无线调试 · adb shell", 2004);
        rbModeShell = mkRadio("Shell · 当前已是 uid 2000", 2005);
        modeGroup.addView(rbModeAuto);
        modeGroup.addView(rbModeRoot);
        modeGroup.addView(rbModeShizuku);
        modeGroup.addView(rbModeAdb);
        modeGroup.addView(rbModeShell);
        modeGroup.setOnCheckedChangeListener(new RadioGroup.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(RadioGroup group, int checkedId) {
                if (loadingFields) return;
                String cm = selectedControlMode();
                prefs.edit().putString("control_mode", cm).commit();
                updateSummary();
                if (envSummary != null) envSummary.setText("当前模式：" + modeShort(cm) + "\n正在切换…");
                String ca = prefs.getString("close_action", "hide");
                syncSettingsToRuntime(cm, ca, prefs.getInt("width", 300), prefs.getInt("x", 30),
                    prefs.getInt("y", 260), prefs.getInt("opacity", 100), true);
            }
        });
        cc.addView(modeGroup);
        TextView modeHint = tv("保存后写入 control 文件，供 CLI 使用", 11);
        modeHint.setTextColor(0xFF5F6368);
        modeHint.setPadding(0, dp(2), 0, dp(10));
        cc.addView(modeHint);
        Button bShizuku = materialBtn("Shizuku 授权并启动 daemon", false);
        bShizuku.setBackgroundTintList(ColorStateList.valueOf(0xFFD8E2FF));
        bShizuku.setTextColor(0xFF001A41);
        cc.addView(bShizuku, new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        bShizuku.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { onShizukuStart(); }
        });

        // 虚拟屏管理
        LinearLayout vc = card(root, "虚拟屏管理");
        tvVdSummary = tv("虚拟屏：检测中…", 13);
        tvVdSummary.setTextColor(0xFF1A1C1E);
        tvVdSummary.setLineSpacing(dp(3), 1f);
        tvVdSummary.setPadding(0, dp(6), 0, dp(6));
        vc.addView(tvVdSummary);
        vdListBox = new LinearLayout(this);
        vdListBox.setOrientation(LinearLayout.VERTICAL);
        vc.addView(vdListBox);
        LinearLayout vdRow = new LinearLayout(this);
        vdRow.setOrientation(LinearLayout.HORIZONTAL);
        vdRow.setPadding(0, dp(6), 0, 0);
        Button bVdNew = materialBtn("新建虚拟屏", true);
        Button bVdRefresh = materialBtn("刷新列表", false);
        addWeighted(vdRow, bVdNew);
        addWeighted(vdRow, bVdRefresh);
        vc.addView(vdRow);
        bVdNew.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { createVirtualDisplay(); }
        });
        bVdRefresh.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { refreshStatus(); }
        });

        // 小窗设置
        LinearLayout oc = card(root, "小窗");
        TextView closeLbl = smallLabel("关闭小窗时");
        oc.addView(closeLbl);
        closeGroup = new RadioGroup(this);
        rbHide = mkRadio("仅关闭小窗", 1001);
        rbDestroy = mkRadio("销毁虚拟屏", 1002);
        rbStop = mkRadio("停止应用", 1003);
        closeGroup.addView(rbHide);
        closeGroup.addView(rbDestroy);
        closeGroup.addView(rbStop);
        oc.addView(closeGroup);
        TextView lookLbl = smallLabel("默认外观");
        lookLbl.setPadding(0, dp(10), 0, dp(2));
        oc.addView(lookLbl);
        LinearLayout row1 = new LinearLayout(this);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        etWidth = addInput(row1, "宽度 px", 300);
        etOpacity = addInput(row1, "透明度 %", 100);
        oc.addView(row1);
        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        etX = addInput(row2, "X", 30);
        etY = addInput(row2, "Y", 260);
        oc.addView(row2);
        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnRow.setPadding(0, dp(12), 0, 0);
        Button save = materialBtn("保存", true);
        Button reset = materialBtn("恢复默认", false);
        addWeighted(btnRow, save);
        addWeighted(btnRow, reset);
        oc.addView(btnRow);
        summary = tv("", 11);
        summary.setTextColor(0xFF5F6368);
        summary.setPadding(0, dp(10), 0, 0);
        oc.addView(summary);

        // 小窗控制
        LinearLayout rc = card(root, "悬浮窗控制");
        statusView = tv("检查中…", 12);
        statusView.setTextColor(0xFF5F6368);
        statusView.setPadding(0, 0, 0, dp(10));
        rc.addView(statusView);
        LinearLayout crow1 = new LinearLayout(this);
        crow1.setOrientation(LinearLayout.HORIZONTAL);
        Button bOpen = materialBtn("打开小窗", true);
        Button bClose = materialBtn("关闭小窗", false);
        addWeighted(crow1, bOpen);
        addWeighted(crow1, bClose);
        rc.addView(crow1);
        LinearLayout crow2 = new LinearLayout(this);
        crow2.setOrientation(LinearLayout.HORIZONTAL);
        crow2.setPadding(0, dp(6), 0, 0);
        Button bDestroy = materialBtn("销毁虚拟屏", false);
        Button bRefresh = materialBtn("刷新状态", false);
        addWeighted(crow2, bDestroy);
        addWeighted(crow2, bRefresh);
        rc.addView(crow2);

        bRefresh.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { refreshStatus(); }
        });
        bOpen.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { controlDaemon("open"); }
        });
        bClose.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { controlDaemon("close"); }
        });
        bDestroy.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { controlDaemon("destroy"); }
        });
        save.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { saveSettings(); }
        });
        reset.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                prefs.edit().putString("close_action", "hide").putString("control_mode", "auto")
                    .putInt("width", 300).putInt("x", 30).putInt("y", 260).putInt("opacity", 100).commit();
                loadFields();
                syncSettingsToRuntime("auto", "hide", 300, 30, 260, 100, false);
                Toast.makeText(MainActivity.this, "已恢复默认设置", Toast.LENGTH_SHORT).show();
                detectEnvironment();
            }
        });

        TextView foot = tv("daemon 127.0.0.1:17891 · OCR 17892", 11);
        foot.setTextColor(0xFF9AA0A6);
        foot.setPadding(dp(4), dp(4), 0, 0);
        root.addView(foot);

        // 详细检测文本只放进弹窗，不在主页堆文字
        detectView = tv("", 12);

        sv.addView(root);
        setContentView(sv);
    }

    LinearLayout card(LinearLayout parent, String title) {
        MaterialCardView c = new MaterialCardView(this);
        c.setCardBackgroundColor(Color.WHITE);
        c.setRadius(dp(20));
        c.setCardElevation(0);
        c.setStrokeColor(0xFFDDE3EC);
        c.setStrokeWidth(dp(1));
        c.setContentPadding(dp(16), dp(14), dp(16), dp(14));
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        if (title != null) {
            TextView t = tv(title, 14);
            t.setTextColor(0xFF0B57D0);
            t.setTypeface(Typeface.DEFAULT_BOLD);
            t.setPadding(0, 0, 0, dp(4));
            content.addView(t);
        }
        c.addView(content);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, 0, 0, dp(12));
        parent.addView(c, lp);
        return content;
    }

    TextView smallLabel(String s) {
        TextView t = tv(s, 12);
        t.setTextColor(0xFF5F6368);
        t.setPadding(0, dp(4), 0, dp(2));
        return t;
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

    EditText addInput(LinearLayout row, String hint, int value) {
        TextInputLayout til = new TextInputLayout(this);
        til.setHint(hint);
        til.setBoxBackgroundMode(TextInputLayout.BOX_BACKGROUND_OUTLINE);
        til.setBoxCornerRadii(dp(12), dp(12), dp(12), dp(12));
        TextInputEditText e = new TextInputEditText(this);
        e.setInputType(InputType.TYPE_CLASS_NUMBER);
        e.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        e.setText(String.valueOf(value));
        til.addView(e);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        lp.setMargins(dp(4), dp(2), dp(4), dp(2));
        row.addView(til, lp);
        return e;
    }

    RadioButton mkRadio(String s, int id) {
        RadioButton rb = new RadioButton(this);
        rb.setId(id);
        rb.setText(s);
        rb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        rb.setTextColor(0xFF1A1C1E);
        rb.setPadding(0, dp(2), 0, dp(2));
        return rb;
    }

    void loadFields() {
        loadingFields = true;
        try {
            loadFieldsInner();
        } finally {
            loadingFields = false;
        }
    }

    void loadFieldsInner() {
        String a = prefs.getString("close_action", "hide");
        if ("destroy".equals(a)) closeGroup.check(rbDestroy.getId());
        else if ("stop_app".equals(a)) closeGroup.check(rbStop.getId());
        else closeGroup.check(rbHide.getId());
        etWidth.setText(String.valueOf(prefs.getInt("width", 300)));
        etX.setText(String.valueOf(prefs.getInt("x", 30)));
        etY.setText(String.valueOf(prefs.getInt("y", 260)));
        etOpacity.setText(String.valueOf(prefs.getInt("opacity", 100)));
        String cm = prefs.getString("control_mode", "auto");
        if ("root".equals(cm)) modeGroup.check(rbModeRoot.getId());
        else if ("shizuku".equals(cm)) modeGroup.check(rbModeShizuku.getId());
        else if ("adb".equals(cm)) modeGroup.check(rbModeAdb.getId());
        else if ("shell".equals(cm)) modeGroup.check(rbModeShell.getId());
        else modeGroup.check(rbModeAuto.getId());
        updateSummary();
    }

    static int num(EditText e, int lo, int hi) {
        try {
            int v = Integer.parseInt(e.getText().toString().trim());
            if (v < lo || v > hi) return -1;
            return v;
        } catch (Throwable t) { return -1; }
    }

    void saveSettings() {
        int w = num(etWidth, 120, 1000);
        int x = num(etX, 0, 2400);
        int y = num(etY, 0, 2400);
        int op = num(etOpacity, 30, 100);
        if (w < 0 || x < 0 || y < 0 || op < 0) {
            Toast.makeText(this, "请输入范围内数字：宽度120-1000，X 0-2400，Y 0-2400，不透明度30-100", Toast.LENGTH_LONG).show();
            return;
        }
        String a = "hide";
        int id = closeGroup.getCheckedRadioButtonId();
        if (id == rbDestroy.getId()) a = "destroy";
        else if (id == rbStop.getId()) a = "stop_app";
        String cm = "auto";
        int mid = modeGroup.getCheckedRadioButtonId();
        if (mid == rbModeRoot.getId()) cm = "root";
        else if (mid == rbModeShizuku.getId()) cm = "shizuku";
        else if (mid == rbModeAdb.getId()) cm = "adb";
        else if (mid == rbModeShell.getId()) cm = "shell";
        prefs.edit().putString("close_action", a).putString("control_mode", cm).putInt("width", w)
            .putInt("x", x).putInt("y", y).putInt("opacity", op).commit();
        updateSummary();
        Toast.makeText(this, "已保存，正在应用…", Toast.LENGTH_SHORT).show();
        syncSettingsToRuntime(cm, a, w, x, y, op, false);
        detectEnvironment();
    }

    /** Persist settings to the daemon/provider and write /data/local/tmp/andcli/control using a privileged channel. */
    void syncSettingsToRuntime(final String cm, final String ca, final int w, final int x, final int y, final int op, final boolean fromModeSwitch) {
        new Thread(new Runnable() { @Override public void run() {
            boolean wrote = false;
            String req = "{\"cmd\":\"settings_set\",\"control_mode\":\"" + cm + "\",\"close_action\":\"" + ca
                + "\",\"width\":" + w + ",\"x\":" + x + ",\"y\":" + y + ",\"opacity\":" + op + "}";
            try {
                JSONObject r = new JSONObject(daemonCall(req, 3500));
                if (r.optBoolean("ok", false)) wrote = true;
            } catch (Throwable ignored) {}
            if (!wrote && ShizukuControl.serviceAlive() && ShizukuControl.appGranted()) {
                try {
                    ShizukuControl.runShell("mkdir -p /data/local/tmp/andcli; echo '" + cm
                        + "' > /data/local/tmp/andcli/control; chmod 644 /data/local/tmp/andcli/control", 4000);
                    wrote = cm.equals(readSmallFile("/data/local/tmp/andcli/control").trim());
                } catch (Throwable ignored) {}
            }
            if (!wrote) {
                try {
                    CommandProvider.exportControlMode(MainActivity.this);
                    wrote = cm.equals(readSmallFile("/data/local/tmp/andcli/control").trim());
                } catch (Throwable ignored) {}
            }
            try { daemonCall("{\"cmd\":\"overlay_reload\"}", 3000); } catch (Throwable ignored) {}
            final boolean fw = wrote;
            runOnUiThread(new Runnable() { @Override public void run() {
                if (!fw) Toast.makeText(MainActivity.this, "模式/设置写入失败，请检查 Shizuku 或 daemon 状态", Toast.LENGTH_LONG).show();
                else if (fromModeSwitch) Toast.makeText(MainActivity.this, "已切换：" + modeShort(cm), Toast.LENGTH_SHORT).show();
                refreshStatus();
                detectEnvironment(false);
            }});
        }}).start();
    }

    void updateSummary() {
        String a = prefs.getString("close_action", "hide");
        String label = "hide".equals(a) ? "仅关闭小窗" : ("destroy".equals(a) ? "关闭并销毁虚拟屏" : "关闭并停止应用");
        String cm = prefs.getString("control_mode", "auto");
        summary.setText("已保存 · " + label + " · " + cm + " · "
            + prefs.getInt("width", 300) + "px · " + prefs.getInt("opacity", 100) + "%");
    }

    static String readTokenFile() {
        try {
            File f = new File("/data/local/tmp/andcli/token");
            if (!f.exists()) return "";
            FileInputStream in = new FileInputStream(f);
            byte[] buf = new byte[(int) Math.min(256, f.length())];
            int n = in.read(buf);
            in.close();
            return n <= 0 ? "" : new String(buf, 0, n, StandardCharsets.UTF_8).trim();
        } catch (Throwable t) { return ""; }
    }

    String daemonCall(String jsonReq, int timeoutMs) {
        Socket s = new Socket();
        try {
            String req = jsonReq.trim();
            String tok = readTokenFile();
            if (tok.isEmpty() && prefs != null) tok = prefs.getString("daemon_token", "");
            if (!tok.isEmpty() && req.startsWith("{") && req.endsWith("}")) {
                String inner = req.substring(1, req.length() - 1).trim();
                req = "{\"token\":\"" + CommandProvider.esc(tok) + "\"" + (inner.isEmpty() ? "" : "," + inner) + "}";
            }
            s.connect(new java.net.InetSocketAddress(InetAddress.getByName("127.0.0.1"), 17891), 1800);
            s.setSoTimeout(timeoutMs);
            s.setTcpNoDelay(true);
            OutputStream os = s.getOutputStream();
            os.write((req + "\n").getBytes(StandardCharsets.UTF_8));
            os.flush();
            BufferedReader r = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
            String line = r.readLine();
            return line == null ? "{\"ok\":false,\"error\":\"empty\"}" : line;
        } catch (Throwable t) {
            return "{\"ok\":false,\"error\":\"daemon_not_reachable\"}";
        } finally {
            try { s.close(); } catch (Throwable ignored) {}
        }
    }

    void refreshStatus() {
        new Thread(new Runnable() {
            @Override public void run() {
                String text;
                boolean online = false, ovShown = false;
                int ovDisplay = -1;
                JSONArray arr = null;
                try {
                    String ov = daemonCall("{\"cmd\":\"overlay_status\"}", 2500);
                    String vd = daemonCall("{\"cmd\":\"vdisplay_list\"}", 2500);
                    JSONObject o = new JSONObject(ov);
                    if (!o.optBoolean("ok", false)) throw new Exception("offline");
                    online = true;
                    ovShown = o.optBoolean("shown", false);
                    ovDisplay = o.optInt("display", -1);
                    arr = new JSONObject(vd).optJSONArray("displays");
                    StringBuilder ids = new StringBuilder();
                    if (arr != null) {
                        for (int i = 0; i < arr.length(); i++) {
                            int id = arr.getJSONObject(i).optInt("display", -1);
                            if (ids.length() > 0) ids.append(", ");
                            ids.append(id);
                        }
                    }
                    String ovText = ovShown
                        ? "显示中 · 虚拟屏 #" + ovDisplay + " · " + o.optInt("opacity", 100) + "%"
                        : "未显示";
                    text = "daemon 在线 · 小窗 " + ovText + " · 虚拟屏 " + (ids.length() == 0 ? "无" : ids.toString());
                } catch (Throwable t) {
                    text = "daemon 未连接 · 先在 App 启动或检查控制方式";
                }
                final String ft = text;
                final boolean fonline = online;
                final boolean fovShown = ovShown;
                final int fovDisplay = ovDisplay;
                final JSONArray farr = arr;
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        if (statusView != null) statusView.setText(ft);
                        renderVDisplays(farr, fonline, fovShown, fovDisplay);
                    }
                });
            }
        }).start();
    }

    void renderVDisplays(JSONArray arr, boolean online, boolean ovShown, int ovDisplay) {
        if (vdListBox == null || tvVdSummary == null) return;
        vdListBox.removeAllViews();
        if (!online) {
            tvVdSummary.setText("虚拟屏管理\ndaemon 未连接");
            return;
        }
        int len = arr == null ? 0 : arr.length();
        if (len == 0) {
            tvVdSummary.setText("当前没有虚拟屏\n点「新建虚拟屏」，或在 Termux 运行 andcli vdisplay create");
            return;
        }
        int sel = prefs.getInt("selected_display", -1);
        boolean found = false;
        for (int i = 0; i < len; i++) {
            JSONObject d = arr.optJSONObject(i);
            if (d != null && d.optInt("display", -1) == sel) found = true;
        }
        if (ovShown && ovDisplay >= 0) {
            sel = ovDisplay;
            prefs.edit().putInt("selected_display", sel).apply();
        } else if (!found) {
            JSONObject last = arr.optJSONObject(len - 1);
            sel = last == null ? -1 : last.optInt("display", -1);
            if (sel >= 0) prefs.edit().putInt("selected_display", sel).apply();
        }
        int sw = 0, sh = 0, sdpi = 0;
        for (int i = 0; i < len; i++) {
            JSONObject d = arr.optJSONObject(i);
            if (d != null && d.optInt("display", -1) == sel) {
                sw = d.optInt("width", 0); sh = d.optInt("height", 0); sdpi = d.optInt("dpi", 0);
            }
        }
        String sum = "当前使用：虚拟屏 #" + sel + " · " + sw + "×" + sh + " · " + sdpi + "dpi";
        if (ovShown && ovDisplay == sel) sum += " · 小窗显示中";
        else if (ovShown && ovDisplay >= 0) sum += " · 小窗在 #" + ovDisplay;
        tvVdSummary.setText(sum);
        for (int i = 0; i < len; i++) {
            final JSONObject d = arr.optJSONObject(i);
            if (d == null) continue;
            final int id = d.optInt("display", -1);
            int w = d.optInt("width", 0), h = d.optInt("height", 0), dpi = d.optInt("dpi", 0);
            int frames = d.optInt("frames", 0);
            long idle = d.optLong("idle_ms", -1);
            boolean selected = id == sel;
            String label = (selected ? "● " : "") + "#" + id + " · " + w + "×" + h + " · " + dpi + "dpi";
            if (ovShown && ovDisplay == id) label += " · 小窗显示中";
            else if (frames <= 0) label += " · 暂无画面";
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(android.view.Gravity.CENTER_VERTICAL);
            row.setPadding(0, dp(4), 0, dp(4));
            TextView lv = tv(label, 12);
            lv.setTextColor(selected ? 0xFF0B57D0 : 0xFF1A1C1E);
            if (selected) lv.setTypeface(Typeface.DEFAULT_BOLD);
            lv.setClickable(true);
            lv.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { selectDisplay(id); }
            });
            LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            row.addView(lv, llp);
            MaterialButton bShow = smallBtn("小窗");
            MaterialButton bDel = smallBtn("销毁");
            bShow.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { showOverlayForDisplay(id); }
            });
            bDel.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { destroyDisplay(id); }
            });
            row.addView(bShow);
            row.addView(bDel);
            vdListBox.addView(row);
        }
    }

    MaterialButton smallBtn(String text) {
        MaterialButton b = new MaterialButton(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        b.setMinHeight(dp(30));
        b.setMinimumHeight(dp(30));
        b.setMinWidth(0);
        b.setInsetTop(0);
        b.setInsetBottom(0);
        b.setCornerRadius(dp(15));
        b.setBackgroundTintList(ColorStateList.valueOf(Color.TRANSPARENT));
        b.setTextColor(0xFF0B57D0);
        b.setStrokeColor(ColorStateList.valueOf(0xFF0B57D0));
        b.setStrokeWidth(dp(1));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMargins(dp(4), 0, 0, 0);
        b.setLayoutParams(lp);
        return b;
    }

    void selectDisplay(int id) {
        prefs.edit().putInt("selected_display", id).apply();
        refreshStatus();
    }

    void createVirtualDisplay() {
        new Thread(new Runnable() { @Override public void run() {
            boolean ok = false; int id = -1; String err = "";
            try {
                JSONObject r = new JSONObject(daemonCall("{\"cmd\":\"vdisplay_create\",\"width\":1080,\"height\":2400,\"dpi\":356}", 6000));
                ok = r.optBoolean("ok", false);
                id = r.optInt("display", -1);
                err = r.optString("error", "");
            } catch (Throwable t) { err = String.valueOf(t); }
            final boolean fok = ok; final int fid = id; final String ferr = err;
            if (fok && fid >= 0) prefs.edit().putInt("selected_display", fid).apply();
            runOnUiThread(new Runnable() { @Override public void run() {
                Toast.makeText(MainActivity.this, fok ? "已新建虚拟屏 #" + fid : "新建虚拟屏失败: " + ferr, Toast.LENGTH_SHORT).show();
            }});
            refreshStatus();
        }}).start();
    }

    void showOverlayForDisplay(final int id) {
        prefs.edit().putInt("selected_display", id).apply();
        new Thread(new Runnable() { @Override public void run() {
            String msg = null;
            try {
                JSONObject r = new JSONObject(daemonCall("{\"cmd\":\"overlay_show\",\"display\":" + id + "}", 8000));
                if (!r.optBoolean("ok", false)) msg = "打开小窗失败: " + r.optString("error", "未知错误");
            } catch (Throwable t) { msg = "daemon 未连接或操作失败"; }
            final String fm = msg;
            runOnUiThread(new Runnable() { @Override public void run() {
                if (fm != null) Toast.makeText(MainActivity.this, fm, Toast.LENGTH_SHORT).show();
            }});
            refreshStatus();
        }}).start();
    }

    void destroyDisplay(final int id) {
        new Thread(new Runnable() { @Override public void run() {
            String msg = null;
            try {
                JSONObject r = new JSONObject(daemonCall("{\"cmd\":\"vdisplay_destroy\",\"display\":" + id + "}", 4000));
                if (!r.optBoolean("ok", false)) msg = "销毁失败: " + r.optString("error", "未知错误");
            } catch (Throwable t) { msg = "daemon 未连接或操作失败"; }
            if (msg == null && prefs.getInt("selected_display", -1) == id) prefs.edit().remove("selected_display").apply();
            final String fm = msg;
            runOnUiThread(new Runnable() { @Override public void run() {
                if (fm != null) Toast.makeText(MainActivity.this, fm, Toast.LENGTH_SHORT).show();
            }});
            refreshStatus();
        }}).start();
    }

    void controlDaemon(final String action) {
        new Thread(new Runnable() {
            @Override public void run() {
                String msg = null;
                try {
                    if ("open".equals(action)) {
                        JSONObject vd = new JSONObject(daemonCall("{\"cmd\":\"vdisplay_list\"}", 3000));
                        JSONArray arr = vd.optJSONArray("displays");
                        if (arr == null || arr.length() == 0) {
                            msg = "没有虚拟屏，请先新建虚拟屏或在 Termux 运行 andcli vdisplay create";
                        } else {
                            int id = prefs.getInt("selected_display", -1);
                            boolean found = false;
                            if (arr != null) for (int i = 0; i < arr.length(); i++) {
                                if (arr.getJSONObject(i).optInt("display", -1) == id) { found = true; break; }
                            }
                            if (!found) id = arr.getJSONObject(arr.length() - 1).optInt("display", -1);
                            prefs.edit().putInt("selected_display", id).apply();
                            JSONObject r = new JSONObject(daemonCall("{\"cmd\":\"overlay_show\",\"display\":" + id + "}", 8000));
                            if (!r.optBoolean("ok", false)) msg = "打开小窗失败: " + r.optString("error", "未知错误");
                        }
                    } else if ("close".equals(action)) {
                        daemonCall("{\"cmd\":\"overlay_hide\"}", 4000);
                    } else if ("destroy".equals(action)) {
                        JSONObject vd = new JSONObject(daemonCall("{\"cmd\":\"vdisplay_list\"}", 3000));
                        JSONArray arr = vd.optJSONArray("displays");
                        if (arr == null || arr.length() == 0) msg = "当前没有虚拟屏";
                        else {
                            int id = prefs.getInt("selected_display", -1);
                            boolean found = false;
                            if (arr != null) for (int i = 0; i < arr.length(); i++) {
                                if (arr.getJSONObject(i).optInt("display", -1) == id) { found = true; break; }
                            }
                            if (!found) id = arr.getJSONObject(arr.length() - 1).optInt("display", -1);
                            daemonCall("{\"cmd\":\"vdisplay_destroy\",\"display\":" + id + "}", 4000);
                        }
                    }
                } catch (Throwable t) {
                    msg = "daemon 未连接或操作失败";
                }
                final String fm = msg;
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        if (fm != null) Toast.makeText(MainActivity.this, fm, Toast.LENGTH_SHORT).show();
                    }
                });
                refreshStatus();
            }
        }).start();
    }

    static String runQuick(String... argv) {
        try {
            ProcessBuilder pb = new ProcessBuilder(argv);
            pb.redirectErrorStream(true);
            Process p = pb.start();
            boolean done = p.waitFor(1200, java.util.concurrent.TimeUnit.MILLISECONDS);
            if (!done) { try { p.destroyForcibly(); } catch (Throwable ignored) {} return ""; }
            BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()));
            StringBuilder sb = new StringBuilder();
            String line;
            long end = System.currentTimeMillis() + 800;
            while (System.currentTimeMillis() < end) {
                while (r.ready() && sb.length() < 400) {
                    int c = r.read();
                    if (c < 0) break;
                    sb.append((char) c);
                }
                if (!r.ready()) break;
            }
            return sb.toString().replace("\r", "").trim();
        } catch (Throwable t) { return ""; }
    }

    static String readSmallFile(String path) {
        try {
            File f = new File(path);
            if (!f.exists()) return "";
            FileInputStream in = new FileInputStream(f);
            byte[] b = new byte[(int) Math.min(8192, f.length())];
            int n = in.read(b);
            in.close();
            return n <= 0 ? "" : new String(b, 0, n, StandardCharsets.UTF_8).trim();
        } catch (Throwable t) { return ""; }
    }

    String selectedControlMode() {
        int mid = modeGroup.getCheckedRadioButtonId();
        if (mid == rbModeRoot.getId()) return "root";
        if (mid == rbModeShizuku.getId()) return "shizuku";
        if (mid == rbModeAdb.getId()) return "adb";
        if (mid == rbModeShell.getId()) return "shell";
        return "auto";
    }

    static String modeShort(String m) {
        if ("root".equals(m)) return "Root（su 启动）";
        if ("shizuku".equals(m)) return "Shizuku（App 启动）";
        if ("adb".equals(m)) return "无线调试（adb）";
        if ("shell".equals(m)) return "Shell（uid 2000）";
        return "自动";
    }

    static String modeLabel(String m) {
        if ("root".equals(m)) return "Root（su → uid 2000）";
        if ("shizuku".equals(m)) return "Shizuku 免 Root（rish）";
        if ("adb".equals(m)) return "无线调试免 Root（adb shell）";
        if ("shell".equals(m)) return "shell(uid 2000) 直接启动";
        return "自动（Root / Shizuku / 无线 ADB / shell）";
    }

    void onShizukuStart() {
        if (!ShizukuControl.serviceAlive()) {
            new com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
                .setTitle("Shizuku 服务未运行")
                .setMessage("先打开 Shizuku 启动服务，再点此按钮授权。")
                .setPositiveButton("知道了", null)
                .show();
            return;
        }
        if (!ShizukuControl.appGranted()) {
            toast("正在请求 Shizuku 授权…");
            try { ShizukuControl.requestPermission(); } catch (Throwable t) { toast("请求 Shizuku 授权失败: " + t); }
            return;
        }
        startShizukuDaemon();
    }

    void startShizukuDaemon() {
        toast("正在通过 Shizuku 以 shell 身份启动 daemon…");
        new Thread(new Runnable() { @Override public void run() {
            String tok = ShizukuControl.randomToken();
            boolean ok = false;
            String err = "";
            try { ok = ShizukuControl.startDaemon(MainActivity.this, tok); }
            catch (Throwable t) { err = String.valueOf(t); }
            final boolean fok = ok;
            final String ferr = err;
            runOnUiThread(new Runnable() { @Override public void run() {
                if (fok) {
                    if (modeGroup != null && rbModeShizuku != null) modeGroup.check(rbModeShizuku.getId());
                    updateSummary();
                    Toast.makeText(MainActivity.this, "Shizuku 启动 daemon 成功（uid 2000），控制模式=shizuku", Toast.LENGTH_LONG).show();
                } else {
                    Toast.makeText(MainActivity.this, "Shizuku 启动 daemon 失败" + (ferr.isEmpty() ? "" : ": " + ferr), Toast.LENGTH_LONG).show();
                }
                detectEnvironment(false);
            }});
        }}).start();
    }

    void detectEnvironment() { detectEnvironment(false); }

    void detectEnvironment(final boolean showDialog) {
        if (envSummary != null) envSummary.setText("当前模式：" + modeShort(selectedControlMode()) + "\n正在检测…");
        if (detectView != null) detectView.setText("环境检测中…");
        new Thread(new Runnable() {
            @Override public void run() {
                StringBuilder detail = new StringBuilder();
                StringBuilder card = new StringBuilder();
                String summaryLine;
                try {
                    int uid = android.os.Process.myUid();
                    int myUser = uid / 100000;
                    String selected = selectedControlMode();
                    String saved = prefs.getString("control_mode", "auto");
                    String cf = readSmallFile("/data/local/tmp/andcli/control");
                    String effective = cf.isEmpty() ? saved : cf;

                    String suPath = "";
                    for (String p : new String[]{"/system/bin/su", "/system/xbin/su", "/sbin/su", "/data/adb/ksu/bin/su", "/data/adb/magisk/su"}) {
                        try { if (new File(p).exists()) { suPath = p; break; } } catch (Throwable ignored) {}
                    }

                    boolean shizuku = false;
                    String shizukuVer = "";
                    try {
                        android.content.pm.PackageInfo pi = getPackageManager().getPackageInfo("moe.shizuku.privileged.api", 0);
                        shizuku = true;
                        shizukuVer = pi.versionName == null ? "" : pi.versionName;
                    } catch (Throwable ignored) {}
                    boolean shizukuSvc = ShizukuControl.serviceAlive();
                    int shizukuSvcVer = ShizukuControl.serviceVersion();
                    boolean shizukuGranted = ShizukuControl.appGranted();
                    String rish = "";
                    for (String p : new String[]{
                        "/data/local/tmp/rish", "/data/local/tmp/shizuku/rish",
                        "/sdcard/rish", "/sdcard/Download/rish", "/storage/emulated/0/Download/rish",
                        "/storage/emulated/0/Android/data/moe.shizuku.privileged.api/files/rish",
                        "/sdcard/Android/data/moe.shizuku.privileged.api/files/rish",
                        "/data/local/tmp/andcli/rish"
                    }) {
                        try { if (new File(p).exists()) { rish = p; break; } } catch (Throwable ignored) {}
                    }

                    boolean dev = false;
                    int wifi = -1;
                    try {
                        dev = Settings.Global.getInt(getContentResolver(), Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) == 1;
                        wifi = Settings.Global.getInt(getContentResolver(), "adb_wifi_enabled", -1);
                    } catch (Throwable ignored) {}
                    boolean wifiConnected = false;
                    try {
                        ConnectivityManager cm = (ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
                        if (cm != null) {
                            for (Network n : cm.getAllNetworks()) {
                                NetworkCapabilities nc = cm.getNetworkCapabilities(n);
                                if (nc != null && nc.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) { wifiConnected = true; break; }
                            }
                        }
                    } catch (Throwable ignored) {}
                    String port = "";

                    boolean online = false;
                    int dpid = -1, duid = -1;
                    String derr = "";
                    try {
                        JSONObject info = new JSONObject(daemonCall("{\"cmd\":\"info\"}", 2200));
                        online = info.optBoolean("ok", false);
                        dpid = info.optInt("pid", -1);
                        duid = info.optInt("uid", -1);
                        derr = info.optString("error", "");
                    } catch (Throwable t) { derr = String.valueOf(t); }

                    String cliResolved = "";
                    String cliRec = "";
                    String cliRish = "";
                    StringBuilder cliExtra = new StringBuilder();
                    try {
                        String cs = readSmallFile("/data/local/tmp/andcli/control_status.json");
                        if (!cs.isEmpty()) {
                            JSONObject cj = new JSONObject(cs);
                            cliResolved = cj.optString("resolved", "");
                            cliRec = cj.optString("recommended", "");
                            cliRish = cj.optString("rish", "");
                            cliExtra.append("CLI 检测(andcli control): resolved=").append(cliResolved.isEmpty() ? "无" : cliResolved)
                                .append(" · su=").append(cj.optBoolean("su", false))
                                .append(" · rish=").append(cj.optString("rish", "").isEmpty() ? "无" : cj.optString("rish", ""))
                                .append(" · adb=").append(cj.optString("adb", "").isEmpty() ? "无" : cj.optString("adb", ""))
                                .append(" · uid=").append(cj.optInt("uid", -1)).append("\n");
                            JSONArray hs = cj.optJSONArray("hints");
                            if (hs != null && hs.length() > 0) {
                                cliExtra.append("提示：");
                                for (int i = 0; i < hs.length() && i < 3; i++) {
                                    if (i > 0) cliExtra.append("；");
                                    String hint = hs.optString(i);
                                    if (hint.startsWith("shizuku:") && shizuku) {
                                        hint = "shizuku: Shizuku App 已安装" + (shizukuVer.isEmpty() ? "" : " v" + shizukuVer)
                                            + "，但 CLI 未在 ~/rish 或 PATH 找到 rish；请导出 rish 并运行 ~/rish -c id 验证";
                                    }
                                    cliExtra.append(hint);
                                }
                                cliExtra.append("\n");
                            }
                        } else {
                            cliExtra.append("CLI 检测: 未找到 control_status.json（在 Termux 运行一次 andcli control 可刷新真实检测）\n");
                        }
                    } catch (Throwable ignored) {}

                    String availability;
                    boolean available = online;
                    if (online) {
                        availability = "✅ 可用 — daemon 在线（pid " + dpid + "，uid " + (duid >= 0 ? duid : uid) + "），CLI 可直接调用"
                            + (duid == 2000 ? "，无需 root" : "");
                    } else {
                        String why;
                        if ("adb".equals(effective) || "adb".equals(selected)) {
                            if (wifi != 1) why = "无线调试未开启（需先连接 WLAN 再打开无线调试）";
                            else if (!wifiConnected) why = "未连接 WLAN";
                            else why = "无线调试已开启但 daemon 未运行；在 Termux 执行 andcli start --via adb，或用配置向导重新配对";
                        } else if ("shizuku".equals(effective) || "shizuku".equals(selected)) {
                            if (!shizuku) why = myUser != 0 ? "当前空间（user " + myUser + "）未安装 Shizuku App；Shizuku 不跨空间可用"
                                : "Shizuku App 未安装";
                            else if (!shizukuSvc) why = "Shizuku 服务未运行/未连接：打开 Shizuku App 启动服务后再点「Shizuku 授权并启动 daemon」";
                            else if (!shizukuGranted) why = "Shizuku 服务运行中，但本 App 未授权：点「Shizuku 授权并启动 daemon」";
                            else why = "本 App 已获 Shizuku 授权，但 daemon 未运行：点「Shizuku 授权并启动 daemon」";
                        } else if ("root".equals(effective) || "root".equals(selected)) {
                            why = suPath.isEmpty() ? "未找到 su（App 沙箱检测）" : "找到 su，但 daemon 未运行；执行 andcli start --via root";
                        } else if ("shell".equals(effective) || "shell".equals(selected)) {
                            why = "daemon 未运行；需在 adb shell/rish 内执行启动命令";
                        } else {
                            why = "daemon 未运行；请用配置向导配对，或在 Termux 执行 andcli start";
                        }
                        availability = "❌ 不可用 — " + why;
                    }
                    String now = new java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(new java.util.Date());

                    card.append("当前模式：").append(modeShort(selected));
                    if (!cf.isEmpty() && !cf.equals(selected)) {
                        card.append("\n注意：配置文件当前是 ").append(modeShort(cf)).append("，点保存或重新选择模式切换");
                    }
                    card.append("\n");
                    card.append("后台服务：").append(online ? "✅ 运行中" + (duid >= 0 ? "（uid " + duid + "）" : "") : "❌ 未运行").append("\n");
                    card.append("可用性：").append(online ? "✅ 可以使用" : availability).append("\n");
                    if ("shizuku".equals(selected)) {
                        card.append("Shizuku：").append(shizuku ? (shizukuSvc ? (shizukuGranted ? "✅ 服务正常 · 已授权" : "⚠️ 服务正常 · 未授权") : "⚠️ 服务未运行") : "❌ 未安装").append("\n");
                    }
                    card.append("WLAN：").append(wifiConnected ? "已连接" : "未连接")
                        .append(" · 无线调试：").append(wifi == 1 ? "已开启" : "已关闭");
                    summaryLine = card.toString();

                    detail.append("App uid: ").append(uid).append(" · 用户/空间: user ").append(myUser).append("\n");
                    detail.append("当前选择: ").append(selected).append(" · 已保存: ").append(saved)
                        .append(" · control 文件: ").append(cf.isEmpty() ? "未写入" : cf)
                        .append(" · 实际生效: ").append(effective).append("\n");
                    detail.append("daemon: ").append(online ? "在线 pid=" + dpid + " uid=" + duid : "未连接" + (derr.isEmpty() ? "" : " (" + derr + ")"))
                        .append("\n");
                    detail.append("可用性: ").append(availability).append("\n");
                    detail.append("Root/su(本机): ").append(suPath.isEmpty() ? "App 沙箱无法访问 su（以 CLI 检测为准）" : "找到 " + suPath).append("\n");
                    detail.append("Shizuku: ").append(shizuku ? "App 已安装" + (shizukuVer.isEmpty() ? "" : " v" + shizukuVer)
                            : ("App 未安装" + (myUser != 0 ? "（当前空间 user " + myUser + "）" : "")))
                        .append("；服务: ").append(shizukuSvc ? "运行中" + (shizukuSvcVer > 0 ? " v" + shizukuSvcVer : "") : "未运行/未连接")
                        .append("；本 App 授权: ").append(shizukuGranted ? "已授权" : "未授权").append("\n");
                    detail.append("Shizuku rish（Termux CLI 可选）: ").append(!rish.isEmpty() ? rish : (cliRish.isEmpty() ? "未找到（仅 CLI 用 rish 启动时需要；本 App 的 Shizuku 模式不需要）" : cliRish + "（CLI 检测）")).append("\n");
                    detail.append("开发者选项: ").append(dev ? "已开启" : "未开启")
                        .append(" · 无线调试: ").append(wifi == 1 ? "已开启" : (wifi == 0 ? "未开启" : "未知"))
                        .append(" · WLAN: ").append(wifiConnected ? "已连接" : "未连接")
                        .append(port.isEmpty() ? "" : " · tcp.port=" + port).append("\n");
                    detail.append(cliExtra);
                    if (!cliRec.isEmpty() && !"none".equals(cliRec)) {
                        detail.append("CLI 建议: ").append(modeLabel(cliRec)).append("\n");
                    }
                    final String finalCard = summaryLine;
                    final String finalDetail = detail.toString();
                    String rishShown = !rish.isEmpty() ? rish : (cliRish.isEmpty() ? "" : cliRish + "（CLI）");
                    final String finalDialog = finalCard + "\n\n"
                        + "App uid " + uid + " · user " + myUser + "\n"
                        + "Root/su：" + (suPath.isEmpty() ? "不可见" : suPath) + "\n"
                        + "Shizuku：" + (shizuku ? "v" + shizukuVer : "未安装")
                        + " · 服务 " + (shizukuSvc ? "运行中" : "未运行")
                        + " · 授权 " + (shizukuGranted ? "是" : "否") + "\n"
                        + "CLI rish：" + (rishShown.isEmpty() ? "未找到" : rishShown) + "\n"
                        + "无线调试：" + (wifi == 1 ? "开" : "关") + " · WLAN " + (wifiConnected ? "已连接" : "未连接");
                    runOnUiThread(new Runnable() {
                        @Override public void run() {
                            if (envSummary != null) envSummary.setText(finalCard);
                            if (detectView != null) detectView.setText(finalDetail);
                            if (showDialog && !isFinishing()) {
                                final String all = finalCard + "\n\n" + finalDetail;
                                new com.google.android.material.dialog.MaterialAlertDialogBuilder(MainActivity.this)
                                    .setTitle("环境检测结果")
                                    .setMessage(finalDialog)
                                    .setPositiveButton("关闭", null)
                                    .setNeutralButton("复制全部", new android.content.DialogInterface.OnClickListener() {
                                        @Override public void onClick(android.content.DialogInterface d, int w) {
                                            ClipboardManager cb = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                                            if (cb != null) cb.setPrimaryClip(ClipData.newPlainText("andcli 环境检测", all));
                                            Toast.makeText(MainActivity.this, "已复制全部检测信息", Toast.LENGTH_SHORT).show();
                                        }
                                    })
                                    .show();
                            }
                        }
                    });
                } catch (Throwable t) {
                    final String err = "当前状态：检测失败 — " + t;
                    runOnUiThread(new Runnable() {
                        @Override public void run() {
                            if (envSummary != null) envSummary.setText(err);
                            if (detectView != null) detectView.setText(err);
                            if (showDialog && !isFinishing()) {
                                new com.google.android.material.dialog.MaterialAlertDialogBuilder(MainActivity.this).setTitle("环境检测失败")
                                    .setMessage(err).setPositiveButton("关闭", null).show();
                            }
                        }
                    });
                }
            }
        }).start();
    }

    void showWizard() {
        startActivity(new Intent(MainActivity.this, WizardActivity.class));
        if (true) return;
        final String mode = selectedControlMode();
        String title = "配置向导 · " + mode;
        String msg;
        if ("root".equals(mode)) {
            msg = "1. 确认手机已 Root（KernelSU / Magisk），并在管理器里给 Termux 授权。\n"
                + "2. 本页选 Root 并保存，或在 Termux 执行：\n   andcli settings set control_mode=root\n"
                + "3. 检测：andcli control 应显示 resolved: root\n"
                + "4. 重启：andcli stop ; andcli start --via root\n\n"
                + "命令：\nandcli control\nandcli start --via root";
        } else if ("shizuku".equals(mode)) {
            msg = "1. 安装并打开 Shizuku App。\n"
                + "2. 开发者选项 → 开启“无线调试”；按 Shizuku 提示输入配对码启动服务。\n"
                + "3. 在 Shizuku 设置页“在终端中使用 Shizuku”把 rish 放到 Termux：~/rish（或从 Shizuku release 下载 rish）。\n"
                + "4. Termux 验证：\n   chmod +x ~/rish\n   ~/rish -c 'id'   # 应输出 uid=2000(shell)\n"
                + "5. 本页选 Shizuku 并保存，或：\n   andcli settings set control_mode=shizuku\n"
                + "6. 先停掉旧 daemon 再启动：\n   andcli stop\n   andcli start --via shizuku\n   andcli control\n\n"
                + "说明：start 在旧 daemon 还在时会直接返回 already_running，不会切换启动方式。";
        } else if ("adb".equals(mode)) {
            msg = "1. 开发者选项 → 开启“无线调试”，手机与 Termux 连同一 Wi-Fi。\n"
                + "2. Termux 安装 adb：\n   pkg install android-tools\n"
                + "3. 无线调试页点“使用配对码配对设备”，查看 IP:端口和配对码：\n   adb pair 手机IP:配对端口\n   adb connect 手机IP:调试端口\n   adb devices   # 应出现设备\n"
                + "4. 本页选无线调试并保存，或：\n   andcli settings set control_mode=adb\n"
                + "5. 启动并验证：\n   andcli stop\n   andcli start --via adb\n   andcli control   # resolved 应为 adb\n\n"
                + "若 adb 断开，重新 adb connect 后再 start。";
        } else if ("shell".equals(mode)) {
            msg = "1. 在 adb shell 或 ~/rish 中得到 uid 2000 的 shell。\n"
                + "2. 在该 shell 中启动（或使用 ANDCLI_NO_SU=1）：\n   ANDCLI_NO_SU=1 andcli start --via shell\n"
                + "3. 验证：andcli control 应显示 uid=2000、resolved=shell\n\n"
                + "说明：在普通 Termux App 里 uid 不是 2000，不能直接选 shell 模式。";
        } else {
            msg = "自动模式按以下顺序探测：Root(su) → 当前 shell(uid 2000) → Shizuku(rish) → 无线 ADB(adb)。\n\n"
                + "建议：先点“检测环境”查看本机资源，再选中一项可用方式点“配置向导”按步骤配置。\n\n"
                + "Termux 侧命令：\nandcli control\nandcli start --via auto\n\n"
                + "如果已有旧的 root daemon，切换启动方式前先执行：\nandcli stop";
        }
        final String copyText = msg;
        new AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(msg)
            .setPositiveButton("复制步骤", new android.content.DialogInterface.OnClickListener() {
                @Override public void onClick(android.content.DialogInterface d, int w) {
                    try {
                        ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                        if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("andcli wizard", copyText));
                        Toast.makeText(MainActivity.this, "已复制配置步骤", Toast.LENGTH_SHORT).show();
                    } catch (Throwable ignored) {}
                }
            })
            .setNegativeButton("关闭", null)
            .show();
    }
}

package com.andcli;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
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

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

public class MainActivity extends Activity {
    static final String PREFS = "andcli_settings";
    SharedPreferences prefs;
    RadioGroup closeGroup;
    RadioButton rbHide, rbDestroy, rbStop;
    RadioGroup modeGroup;
    RadioButton rbModeAuto, rbModeRoot, rbModeShizuku, rbModeAdb, rbModeShell;
    EditText etWidth, etX, etY, etOpacity;
    TextView summary;
    TextView statusView;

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
        buildUi();
        loadFields();
        Intent i = new Intent(this, OcrService.class);
        if (android.os.Build.VERSION.SDK_INT >= 26) startForegroundService(i); else startService(i);
        refreshStatus();
    }

    void buildUi() {
        ScrollView sv = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(22), dp(24), dp(22), dp(32));
        root.addView(tv("andcli 设置", 24));
        TextView sub = tv("修改后点保存设置，下一次打开小窗生效。关闭按钮在小窗右上角 ×。", 13);
        sub.setPadding(0, dp(6), 0, dp(14));
        root.addView(sub);

        root.addView(tv("关闭小窗时的动作", 17));
        closeGroup = new RadioGroup(this);
        rbHide = mkRadio("仅关闭小窗（应用继续在虚拟屏运行）", 1001);
        rbDestroy = mkRadio("关闭小窗并销毁虚拟屏", 1002);
        rbStop = mkRadio("关闭小窗并停止应用（销毁虚拟屏 + 强制停止当前应用）", 1003);
        closeGroup.addView(rbHide);
        closeGroup.addView(rbDestroy);
        closeGroup.addView(rbStop);
        root.addView(closeGroup);

        TextView hm = tv("免 Root 控制方式（启动 daemon 的方式）", 17);
        hm.setPadding(0, dp(18), 0, 0);
        root.addView(hm);
        TextView hmNote = tv("Root 模式用 su 切到 shell(2000)；Shizuku 模式通过 rish 以 shell 身份启动；无线调试模式通过 adb shell 启动；保存后会写入 /data/local/tmp/andcli/control 供 andcli CLI 读取。", 12);
        hmNote.setPadding(0, dp(4), 0, dp(4));
        root.addView(hmNote);
        modeGroup = new RadioGroup(this);
        modeGroup.setOrientation(RadioGroup.VERTICAL);
        rbModeAuto = mkRadio("自动（优先 Root，其次 Shizuku / 无线 ADB / 当前 shell）", 2001);
        rbModeRoot = mkRadio("Root（su -> uid 2000）", 2002);
        rbModeShizuku = mkRadio("Shizuku 免 Root（rish）", 2003);
        rbModeAdb = mkRadio("无线调试免 Root（adb shell）", 2004);
        rbModeShell = mkRadio("已处于 shell(uid 2000) 时直接启动", 2005);
        modeGroup.addView(rbModeAuto);
        modeGroup.addView(rbModeRoot);
        modeGroup.addView(rbModeShizuku);
        modeGroup.addView(rbModeAdb);
        modeGroup.addView(rbModeShell);
        root.addView(modeGroup);

        TextView h2 = tv("小窗默认显示参数", 17);
        h2.setPadding(0, dp(18), 0, 0);
        root.addView(h2);
        etWidth = mkNum(root, "默认宽度（像素，120-1000）", 300);
        etX = mkNum(root, "默认左上角 X（像素）", 30);
        etY = mkNum(root, "默认左上角 Y（像素）", 260);
        etOpacity = mkNum(root, "不透明度（30-100）", 100);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, dp(20), 0, 0);
        Button save = new Button(this);
        save.setText("保存设置");
        save.setAllCaps(false);
        LinearLayout.LayoutParams lp1 = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        lp1.setMargins(0, 0, dp(8), 0);
        row.addView(save, lp1);
        Button reset = new Button(this);
        reset.setText("恢复默认");
        reset.setAllCaps(false);
        row.addView(reset, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(row);

        summary = tv("", 13);
        summary.setPadding(0, dp(14), 0, 0);
        root.addView(summary);
        TextView foot = tv("daemon: 127.0.0.1:17891\nOCR: 127.0.0.1:17892\n命令行查看：andcli settings", 12);
        foot.setPadding(0, dp(18), 0, 0);
        root.addView(foot);

        TextView h3 = tv("小窗控制", 17);
        h3.setPadding(0, dp(22), 0, 0);
        root.addView(h3);
        statusView = tv("daemon: 检查中…", 13);
        statusView.setPadding(0, dp(8), 0, dp(8));
        root.addView(statusView);
        LinearLayout crow1 = new LinearLayout(this);
        crow1.setOrientation(LinearLayout.HORIZONTAL);
        Button bRefresh = new Button(this); bRefresh.setText("刷新状态"); bRefresh.setAllCaps(false);
        Button bOpen = new Button(this); bOpen.setText("打开小窗"); bOpen.setAllCaps(false);
        crow1.addView(bRefresh, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        crow1.addView(bOpen, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(crow1);
        LinearLayout crow2 = new LinearLayout(this);
        crow2.setOrientation(LinearLayout.HORIZONTAL);
        Button bClose = new Button(this); bClose.setText("关闭小窗"); bClose.setAllCaps(false);
        Button bDestroy = new Button(this); bDestroy.setText("销毁虚拟屏"); bDestroy.setAllCaps(false);
        crow2.addView(bClose, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        crow2.addView(bDestroy, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(crow2);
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
                CommandProvider.exportControlMode(MainActivity.this);
                loadFields();
                new Thread(new Runnable() {
                    @Override public void run() {
                        daemonCall("{\"cmd\":\"overlay_reload\"}", 3000);
                        refreshStatus();
                    }
                }).start();
                Toast.makeText(MainActivity.this, "已恢复默认设置", Toast.LENGTH_SHORT).show();
            }
        });
        sv.addView(root);
        setContentView(sv);
    }

    RadioButton mkRadio(String s, int id) {
        RadioButton rb = new RadioButton(this);
        rb.setId(id);
        rb.setText(s);
        rb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        rb.setPadding(0, dp(6), 0, dp(6));
        return rb;
    }

    EditText mkNum(LinearLayout p, String label, int value) {
        TextView t = tv(label, 14);
        t.setPadding(0, dp(10), 0, dp(2));
        p.addView(t);
        EditText e = new EditText(this);
        e.setInputType(InputType.TYPE_CLASS_NUMBER);
        e.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        e.setText(String.valueOf(value));
        p.addView(e);
        return e;
    }

    void loadFields() {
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
        CommandProvider.exportControlMode(this);
        updateSummary();
        Toast.makeText(this, "已保存，已尝试应用到当前小窗", Toast.LENGTH_SHORT).show();
        new Thread(new Runnable() {
            @Override public void run() {
                daemonCall("{\"cmd\":\"overlay_reload\"}", 3000);
                refreshStatus();
            }
        }).start();
    }

    void updateSummary() {
        String a = prefs.getString("close_action", "hide");
        String label = "hide".equals(a) ? "仅关闭小窗" : ("destroy".equals(a) ? "关闭并销毁虚拟屏" : "关闭并停止应用");
        String cm = prefs.getString("control_mode", "auto");
        summary.setText("当前保存：" + label + " · 控制 " + cm + " · 宽 " + prefs.getInt("width", 300)
            + "px · 位置 (" + prefs.getInt("x", 30) + "," + prefs.getInt("y", 260)
            + ") · 不透明度 " + prefs.getInt("opacity", 100) + "%");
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

    static String daemonCall(String jsonReq, int timeoutMs) {
        Socket s = new Socket();
        try {
            String req = jsonReq.trim();
            String tok = readTokenFile();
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
                try {
                    String ov = daemonCall("{\"cmd\":\"overlay_status\"}", 2500);
                    String vd = daemonCall("{\"cmd\":\"vdisplay_list\"}", 2500);
                    JSONObject o = new JSONObject(ov);
                    if (!o.optBoolean("ok", false)) throw new Exception("offline");
                    JSONArray arr = new JSONObject(vd).optJSONArray("displays");
                    StringBuilder ids = new StringBuilder();
                    if (arr != null) {
                        for (int i = 0; i < arr.length(); i++) {
                            int id = arr.getJSONObject(i).optInt("display", -1);
                            if (ids.length() > 0) ids.append(", ");
                            ids.append(id);
                        }
                    }
                    String ovText = o.optBoolean("shown", false)
                        ? "显示中 · display " + o.optInt("display", -1) + " · " + o.optInt("opacity", 100) + "%"
                        : "未显示";
                    text = "daemon: 在线\n小窗: " + ovText + "\n虚拟屏: " + (ids.length() == 0 ? "无" : ids.toString());
                } catch (Throwable t) {
                    text = "daemon: 未连接\n先在 Termux 运行 andcli start 创建虚拟屏";
                }
                final String ft = text;
                runOnUiThread(new Runnable() {
                    @Override public void run() { statusView.setText(ft); }
                });
            }
        }).start();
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
                            msg = "没有虚拟屏，请先在 Termux 运行 andcli vdisplay create";
                        } else {
                            int id = arr.getJSONObject(arr.length() - 1).optInt("display", -1);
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
                            int id = arr.getJSONObject(arr.length() - 1).optInt("display", -1);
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
}

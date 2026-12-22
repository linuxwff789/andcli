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

public class MainActivity extends Activity {
    static final String PREFS = "andcli_settings";
    SharedPreferences prefs;
    RadioGroup closeGroup;
    RadioButton rbHide, rbDestroy, rbStop;
    EditText etWidth, etX, etY, etOpacity;
    TextView summary;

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

        save.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { saveSettings(); }
        });
        reset.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                prefs.edit().putString("close_action", "hide").putInt("width", 300)
                    .putInt("x", 30).putInt("y", 260).putInt("opacity", 100).apply();
                loadFields();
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
        prefs.edit().putString("close_action", a).putInt("width", w)
            .putInt("x", x).putInt("y", y).putInt("opacity", op).apply();
        updateSummary();
        Toast.makeText(this, "已保存，下一次打开小窗生效", Toast.LENGTH_SHORT).show();
    }

    void updateSummary() {
        String a = prefs.getString("close_action", "hide");
        String label = "hide".equals(a) ? "仅关闭小窗" : ("destroy".equals(a) ? "关闭并销毁虚拟屏" : "关闭并停止应用");
        summary.setText("当前保存：" + label + " · 宽 " + prefs.getInt("width", 300)
            + "px · 位置 (" + prefs.getInt("x", 30) + "," + prefs.getInt("y", 260)
            + ") · 不透明度 " + prefs.getInt("opacity", 100) + "%");
    }
}

package com.andcli;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.view.Gravity;
import android.widget.TextView;

public class MainActivity extends Activity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        TextView tv = new TextView(this);
        tv.setText("andcli\n\nOCR service: 127.0.0.1:17892\nML Kit Chinese + Latin (on-device)\n\nDaemon: com.andcli.UiDaemon (app_process, uid 2000)");
        tv.setTextSize(16);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(48, 120, 48, 120);
        setContentView(tv);
        Intent i = new Intent(this, OcrService.class);
        if (android.os.Build.VERSION.SDK_INT >= 26) startForegroundService(i); else startService(i);
    }
}

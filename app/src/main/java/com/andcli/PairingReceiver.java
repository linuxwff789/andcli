package com.andcli;

import android.app.RemoteInput;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;

/** Receives the 6-digit pairing code from the notification RemoteInput without leaving Settings. */
public class PairingReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        if (intent == null || !PairingManager.ACTION_CODE.equals(intent.getAction())) return;
        Bundle results = RemoteInput.getResultsFromIntent(intent);
        String code = "";
        if (results != null) {
            CharSequence cs = results.getCharSequence(PairingManager.KEY_CODE);
            if (cs != null) code = cs.toString();
        }
        code = normalize(code);
        if (code == null) {
            PairingManager.post(context, "配对码格式不对", "请输入 6 位数字配对码。下拉通知栏，点「输入配对码」重新填写。", true, true, false);
            return;
        }
        PairingManager.post(context, "正在配对…", "正在用配对码连接本机无线调试…", false, true, false);
        Intent svc = new Intent(context, PairingService.class);
        svc.setAction(PairingService.ACTION_PAIR);
        svc.putExtra("code", code);
        try {
            context.startForegroundService(svc);
        } catch (Throwable t) {
            PairingManager.post(context, "启动配对服务失败", String.valueOf(t), true, true, false);
        }
    }

    static String normalize(String raw) {
        if (raw == null) return null;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == ' ' || c == '-' || c == '－' || c == '‐' || c == '‑' || c == '–' || c == '—' || c == '\n' || c == '\r' || c == '\t') continue;
            if (c >= '０' && c <= '９') c = (char) ('0' + (c - '０'));
            if (c < '0' || c > '9') return null;
            sb.append(c);
        }
        return sb.length() == 6 ? sb.toString() : null;
    }
}

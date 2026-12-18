package com.demo.ticketmonitor;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;

/** 开机自启：手机重启后，如果之前开着监控，就自动恢复 */
public class BootReceiver extends BroadcastReceiver {

    private static final String PREFS = "ticket_prefs";
    private static final String KEY_AUTO_START = "auto_start";

    @Override
    public void onReceive(Context context, Intent intent) {
        String action = intent.getAction();
        if (Intent.ACTION_BOOT_COMPLETED.equals(action)
                || Intent.ACTION_LOCKED_BOOT_COMPLETED.equals(action)) {
            SharedPreferences sp = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            if (sp.getBoolean(KEY_AUTO_START, false)) {
                // Android 12+ 从后台启动前台服务有限制，这里做保护（真实设备可能需要用户先打开一次 App）
                try {
                    MonitorService.start(context);
                } catch (Exception ignored) {
                }
            }
        }
    }

    static void setAutoStart(Context c, boolean on) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_AUTO_START, on).apply();
    }
}

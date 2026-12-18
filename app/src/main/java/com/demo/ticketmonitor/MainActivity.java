package com.demo.ticketmonitor;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.PowerManager;
import android.provider.Settings;
import android.view.View;
import android.widget.Button;
import android.widget.TextView;
import android.widget.Toast;

/** 主界面：启动/停止监控 + 必备权限引导 */
public class MainActivity extends Activity {

    private TextView tvStatus;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        NotificationHelper.createChannels(this);

        tvStatus = new TextView(this);
        tvStatus.setTextSize(16);
        tvStatus.setPadding(40, 40, 40, 20);
        updateStatusText();

        Button btnStart = new Button(this);
        btnStart.setText("启动后台监控");
        btnStart.setOnClickListener(v -> {
            requestNotificationPermissionIfNeeded();
            requestBatteryWhitelist();
            BootReceiver.setAutoStart(this, true);
            MonitorService.start(this);
            Toast.makeText(this, "监控已启动，可锁屏观察通知", Toast.LENGTH_SHORT).show();
            tvStatus.setText("状态：✅ 监控运行中\n每 15 秒查一次票\n下拉通知栏可看到常驻通知");
        });

        Button btnStop = new Button(this);
        btnStop.setText("停止监控");
        btnStop.setOnClickListener(v -> {
            stopService(new Intent(this, MonitorService.class));
            BootReceiver.setAutoStart(this, false);
            Toast.makeText(this, "监控已停止", Toast.LENGTH_SHORT).show();
            tvStatus.setText("状态：⏹ 已停止");
        });

        Button btnTest = new Button(this);
        btnTest.setText("发一条测试通知");
        btnTest.setOnClickListener(v -> {
            requestNotificationPermissionIfNeeded();
            NotificationHelper.sendAlert(this, "🎫 测试通知", "如果你看到这条，说明本地通知通道正常！");
        });

        android.widget.LinearLayout root = new android.widget.LinearLayout(this);
        root.setOrientation(android.widget.LinearLayout.VERTICAL);
        root.setPadding(20, 20, 20, 20);
        root.addView(tvStatus);
        root.addView(btnStart);
        root.addView(btnStop);
        root.addView(btnTest);
        setContentView(root);
    }

    private void updateStatusText() {
        tvStatus.setText("12306 余票监控 · 验证 Demo\n\n"
                + "本 Demo 用模拟数据验证：\n"
                + "① 后台前台服务保活\n"
                + "② 定时查票\n"
                + "③ 本地通知（无需服务器）\n\n"
                + "点下方按钮开始。");
    }

    /** Android 13+ 发通知必须先拿到运行时权限 */
    private void requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, 1);
        }
    }

    /** 引导用户把 App 加入电池优化白名单（国产 ROM 保活的关键一步） */
    private void requestBatteryWhitelist() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            if (pm != null && !pm.isIgnoringBatteryOptimizations(getPackageName())) {
                try {
                    Intent i = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
                    i.setData(Uri.parse("package:" + getPackageName()));
                    startActivity(i);
                } catch (Exception e) {
                    // 部分机型不支持该设置页，忽略
                }
            }
        }
    }
}

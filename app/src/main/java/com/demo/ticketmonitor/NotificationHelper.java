package com.demo.ticketmonitor;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

/** 本地通知封装：创建通知渠道 + 发通知（全程 APP 自己发，不需要服务器） */
public class NotificationHelper {

    private static final String CHANNEL_MONITOR = "channel_monitor";   // 常驻监控通知（低优先级）
    private static final String CHANNEL_ALERT = "channel_alert";       // 发现余票提醒（高优先级）

    /** 应用一启动就创建通知渠道（Android 8+ 必须） */
    static void createChannels(Context c) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);

            NotificationChannel monitor = new NotificationChannel(
                    CHANNEL_MONITOR, "监控状态", NotificationManager.IMPORTANCE_LOW);
            monitor.setDescription("显示后台监控是否在运行");
            nm.createNotificationChannel(monitor);

            NotificationChannel alert = new NotificationChannel(
                    CHANNEL_ALERT, "余票提醒", NotificationManager.IMPORTANCE_HIGH);
            alert.setDescription("查到余票时提醒你");
            nm.createNotificationChannel(alert);
        }
    }

    /** 常驻通知：让服务以前台方式运行，系统不易杀掉 */
    static Notification buildForegroundNotification(Context c, String text) {
        PendingIntent pi = PendingIntent.getActivity(
                c, 0, new Intent(c, MainActivity.class),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Notification.Builder b = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(c, CHANNEL_MONITOR)
                : new Notification.Builder(c);

        return b.setSmallIcon(android.R.drawable.ic_popup_sync)
                .setContentTitle("余票监控运行中")
                .setContentText(text)
                .setContentIntent(pi)
                .setOngoing(true)
                .build();
    }

    /** 发现余票时的提醒通知（锁屏也能在通知栏看到） */
    static void sendAlert(Context c, String title, String text) {
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        PendingIntent pi = PendingIntent.getActivity(
                c, 1, new Intent(c, MainActivity.class),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Notification.Builder b = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(c, CHANNEL_ALERT)
                : new Notification.Builder(c);

        Notification n = b.setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle(title)
                .setContentText(text)
                .setContentIntent(pi)
                .setAutoCancel(true)
                .build();

        // 通知 id 用递增随机数，保证每次提醒都是一条新通知
        nm.notify((int) (System.currentTimeMillis() % 100000), n);
    }

    /** 更新常驻通知的文字（显示已查询次数） */
    static void updateForeground(Context c, String text) {
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        nm.notify(MonitorService.FOREGROUND_ID, buildForegroundNotification(c, text));
    }
}

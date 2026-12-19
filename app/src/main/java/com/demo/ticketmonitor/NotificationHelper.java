package com.demo.ticketmonitor;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.media.AudioAttributes;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;

/** 本地通知封装：创建通知渠道 + 发通知（全程 APP 自己发，不需要服务器） */
public class NotificationHelper {

    // ★ 渠道 ID 带版本号：覆盖安装时系统不会更新已存在渠道的重要性/声音/锁屏可见性，
    //   换 ID 才能强制以新配置重建。若以后再改渠道配置，记得把 _v2 递增。
    private static final String CHANNEL_MONITOR = "channel_monitor_v2";   // 常驻监控通知（低优先级）
    private static final String CHANNEL_ALERT = "channel_alert_v2";       // 发现余票提醒（高优先级 + 锁屏弹窗）
    // 旧渠道 ID（用于覆盖安装时删除，避免系统继续用旧的低优先级配置）
    private static final String OLD_CHANNEL_MONITOR = "channel_monitor";
    private static final String OLD_CHANNEL_ALERT = "channel_alert";

    /** 应用一启动就创建通知渠道（Android 8+ 必须） */
    static void createChannels(Context c) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);

            // ★ 删除旧渠道：老版本装的 App 里 channel_alert 是低优先级且无全屏配置，
            //   系统会一直用它而不应用新配置。删掉后下面用 _v2 全新重建。
            try {
                nm.deleteNotificationChannel(OLD_CHANNEL_MONITOR);
                nm.deleteNotificationChannel(OLD_CHANNEL_ALERT);
            } catch (Exception ignored) {
            }

            NotificationChannel monitor = new NotificationChannel(
                    CHANNEL_MONITOR, "监控状态", NotificationManager.IMPORTANCE_LOW);
            monitor.setDescription("显示后台监控是否在运行");
            nm.createNotificationChannel(monitor);

            NotificationChannel alert = new NotificationChannel(
                    CHANNEL_ALERT, "余票提醒（锁屏弹窗）", NotificationManager.IMPORTANCE_HIGH);
            alert.setDescription("查到余票时以全屏方式提醒，锁屏也能看到");
            // 锁屏可见：锁屏界面显示完整内容，而不是隐藏为"敏感通知"
            alert.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
            // 声音：系统默认通知音
            AudioAttributes aa = new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build();
            alert.setSound(Settings.System.DEFAULT_NOTIFICATION_URI, aa);
            // 振动：两段式，静音/锁屏时也能察觉
            alert.enableVibration(true);
            alert.setVibrationPattern(new long[]{0, 400, 200, 400});
            // 呼吸灯（有硬件支持时）
            alert.enableLights(true);
            alert.setLightColor(Color.RED);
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

    /** 发现余票时的提醒通知：锁屏时像来电一样全屏弹出 */
    static void sendAlert(Context c, String title, String text) {
        // 兜底：确保发通知前渠道一定存在（覆盖安装 / 服务未启动等边缘场景）
        createChannels(c);
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);

        // 点击通知 → 打开主页
        PendingIntent tapPi = PendingIntent.getActivity(
                c, 1, new Intent(c, MainActivity.class),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        // 全屏提醒 Intent：锁屏时由系统直接唤醒 AlertActivity 覆盖锁屏（后台启动 Activity 的豁免场景）
        Intent full = new Intent(c, AlertActivity.class);
        full.putExtra("title", title);
        full.putExtra("text", text);
        full.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent fullPi = PendingIntent.getActivity(
                c, 2, full, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Notification.Builder b = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(c, CHANNEL_ALERT)
                : new Notification.Builder(c);

        Notification n = b.setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle(title)
                .setContentText(text)
                .setContentIntent(tapPi)
                .setAutoCancel(true)
                .setVisibility(Notification.VISIBILITY_PUBLIC)   // 锁屏显示完整内容
                .setCategory(Notification.CATEGORY_ALARM)         // 归类为闹钟，利于全屏权限判定
                .setPriority(Notification.PRIORITY_HIGH)          // 旧版本兼容（API 26+ 由渠道决定）
                .setSound(Settings.System.DEFAULT_NOTIFICATION_URI)
                .setVibrate(new long[]{0, 400, 200, 400})
                .setFullScreenIntent(fullPi, true)                // ★ 锁屏弹窗的关键
                .build();

        // 通知 id 用递增随机数，保证每次提醒都是一条新通知
        nm.notify((int) (System.currentTimeMillis() % 100000), n);

        // ★ 第二条独立唤醒通道：闹钟（setAlarmClock）。
        //   国产 ROM 对全屏通知权限管得严，但"闹钟"是系统豁免的后台启动场景，
        //   国产 ROM 也普遍放行。用 setAlarmClock 在 2 秒后拉起 AlertActivity，
        //   即使 FullScreenIntent 被拦，锁屏仍能弹窗。两条路都走，互为兜底。
        scheduleAlarmWakeup(c, title, text);
    }

    /** 用闹钟通道拉起全屏提醒页（后台启动 Activity 的系统豁免，国产 ROM 较宽松） */
    private static void scheduleAlarmWakeup(Context c, String title, String text) {
        try {
            AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
            if (am == null) return;
            Intent i = new Intent(c, AlertActivity.class);
            i.putExtra("title", title);
            i.putExtra("text", text);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            // requestCode 用 3，与通知的 fullPi(2) 区分，避免互相覆盖
            PendingIntent pi = PendingIntent.getActivity(
                    c, 3, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            // setAlarmClock 带 showIntent，锁屏时钟会显示闹钟图标，且触发时允许启动 Activity
            long triggerAt = System.currentTimeMillis() + 2000L;
            AlarmManager.AlarmClockInfo info = new AlarmManager.AlarmClockInfo(triggerAt, pi);
            am.setAlarmClock(info, pi);
        } catch (Exception ignored) {
            // 某些 ROM 可能限制闹钟，失败也不影响普通通知路径
        }
    }

    /** 更新常驻通知的文字（显示已查询次数） */
    static void updateForeground(Context c, String text) {
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        nm.notify(MonitorService.FOREGROUND_ID, buildForegroundNotification(c, text));
    }
}

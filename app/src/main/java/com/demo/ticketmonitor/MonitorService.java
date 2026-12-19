package com.demo.ticketmonitor;

import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;
import android.util.Log;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * 前台服务：整个 Demo 的核心。
 * 1) 以前台方式常驻（带常驻通知），系统不易杀掉；
 * 2) 用定时器周期性"查票"（当前为模拟）；
 * 3) 查到票 → 发本地通知（APP 自己发，无需服务器）；
 * 4) 用唤醒锁对抗锁屏后的 CPU 休眠。
 */
public class MonitorService extends Service {

    public static final int FOREGROUND_ID = 1001;
    private static final String TAG = "MonitorService";
    private static final long INTERVAL_SECONDS = 30;   // 每 30 秒读一次结果（真实模式读后端缓存，演示模式看效果）

    private ScheduledExecutorService scheduler;
    private PowerManager.WakeLock wakeLock;
    private TicketChecker checker;
    private int checkCount = 0;

    @Override
    public void onCreate() {
        super.onCreate();
        NotificationHelper.createChannels(this);
        checker = new TicketChecker(this);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        Log.d(TAG, "监控服务启动");

        // 1) 挂常驻通知，升级为前台服务（Android 12+ 必须在 5 秒内调用）
        startForeground(FOREGROUND_ID,
                NotificationHelper.buildForegroundNotification(this, "准备开始查询…"));

        // 2) 申请唤醒锁：锁屏后仍让 CPU 干活（注意：国产 ROM 还需用户手动加白名单，见说明）
        acquireWakeLock();

        // 3) 启动定时任务：固定周期查票
        if (scheduler == null || scheduler.isShutdown()) {
            scheduler = Executors.newSingleThreadScheduledExecutor();
            scheduler.scheduleAtFixedRate(this::doCheck, 0, INTERVAL_SECONDS, TimeUnit.SECONDS);
        }
        return START_STICKY; // 被系统杀掉后尽量自动拉起
    }

    private void doCheck() {
        try {
            // 每次查票前续一次唤醒锁，防止超时后锁屏 CPU 休眠导致定时任务停摆
            acquireWakeLock();
            checkCount++;
            TicketChecker.Result result = checker.check();

            // 更新常驻通知，显示已查询次数（证明服务还活着）
            NotificationHelper.updateForeground(this,
                    "已查询 " + checkCount + " 次 · 最近：" + result.summary);

            // 查到余票 → 发本地提醒通知
            if (result.hasTicket) {
                NotificationHelper.sendAlert(this, "🎫 发现余票！", result.summary);
            }
            Log.d(TAG, result.summary);
        } catch (Exception e) {
            Log.e(TAG, "查询异常", e);
        }
    }

    @Override
    public void onDestroy() {
        Log.d(TAG, "监控服务停止");
        if (scheduler != null) {
            scheduler.shutdownNow();
            scheduler = null;
        }
        if (wakeLock != null && wakeLock.isHeld()) {
            wakeLock.release();
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    /** 获取/续期唤醒锁：锁屏后阻止 CPU 休眠，保证定时查票持续触发 */
    private void acquireWakeLock() {
        if (wakeLock == null) {
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ticketmonitor:check");
        }
        if (!wakeLock.isHeld()) {
            // 单次最多持锁 10 分钟防止泄漏；doCheck 每 15 秒会续期，实际不会过期
            wakeLock.acquire(10 * 60 * 1000L);
        }
    }

    /** 供外部（开机自启 / 界面）启动服务，兼容各 Android 版本 */
    static void start(Context c) {
        Intent i = new Intent(c, MonitorService.class);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            c.startForegroundService(i);
        } else {
            c.startService(i);
        }
    }
}

package com.demo.ticketmonitor;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.PowerManager;
import android.provider.Settings;
import android.webkit.JavascriptInterface;
import android.webkit.WebView;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * JS ↔ 原生桥接，注入为 window.Android。
 * 页面负责 UI 与数据渲染；这里提供：服务器地址/token 存储、HTTP 请求、
 * 后台服务控制、通知、权限引导。所有耗时操作放子线程，回调切回主线程。
 */
public class JsBridge {

    private static final String PREFS = "apk_config";
    private static final String KEY_SERVER = "server_url";
    private static final String KEY_TOKEN = "token";
    private static final String KEY_DEMO_ALERT = "demo_alert";
    private static final String KEY_DEMO_TASKS = "demo_tasks_json";   // 前端同步过来的监控任务，供后台模拟通知使用


    private final Activity activity;
    private final WebView webView;

    JsBridge(Activity activity, WebView webView) {
        this.activity = activity;
        this.webView = webView;
    }

    private SharedPreferences sp() {
        return activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    // ---------------- 配置存储 ----------------

    @JavascriptInterface
    public String getServerUrl() {
        return sp().getString(KEY_SERVER, "");
    }

    @JavascriptInterface
    public void setServerUrl(String url) {
        sp().edit().putString(KEY_SERVER, url == null ? "" : url).apply();
    }

    @JavascriptInterface
    public String getToken() {
        return sp().getString(KEY_TOKEN, "");
    }

    @JavascriptInterface
    public void setToken(String token) {
        sp().edit().putString(KEY_TOKEN, token == null ? "" : token).apply();
    }

    // ---------------- HTTP 请求 ----------------

    /**
     * JS 调用：Android.apiRequest(method, path, bodyJson, cbId)
     * 完成后回调 JS：window.__apiDispatch(cbId, respString)
     */
    @JavascriptInterface
    public void apiRequest(String method, String path, final String body, final String cbId) {
        final String m = (method == null ? "GET" : method.toUpperCase());
        final String p = (path == null ? "" : path);
        new Thread(() -> {
            String resp;
            HttpURLConnection conn = null;
            try {
                String base = getServerUrl();
                if (base.isEmpty()) {
                    callback(cbId, "{\"error\":\"未配置服务器地址\"}");
                    return;
                }
                URL url = new URL(base + p);
                conn = (HttpURLConnection) url.openConnection();
                conn.setRequestMethod(m);
                conn.setConnectTimeout(10000);
                conn.setReadTimeout(15000);
                conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                String token = getToken();
                if (token != null && !token.isEmpty()) {
                    conn.setRequestProperty("Authorization", "Bearer " + token);
                }
                if (("POST".equals(m) || "PUT".equals(m)) && body != null && !body.isEmpty()) {
                    conn.setDoOutput(true);
                    OutputStream os = conn.getOutputStream();
                    os.write(body.getBytes("UTF-8"));
                    os.flush();
                    os.close();
                }
                int code = conn.getResponseCode();
                InputStream is = (code >= 200 && code < 300) ? conn.getInputStream() : conn.getErrorStream();
                resp = readStream(is);
                if (resp == null || resp.isEmpty()) resp = "{}";

                // 登录成功自动记住 token
                if (p.contains("password-login") && code >= 200 && code < 300) {
                    try {
                        JSONObject jo = new JSONObject(resp);
                        String t = jo.optString("token", "");
                        if (!t.isEmpty()) setToken(t);
                    } catch (Exception ignored) {
                    }
                }
            } catch (Exception e) {
                JSONObject err = new JSONObject();
                try {
                    err.put("error", e.getMessage() == null ? "网络请求失败" : e.getMessage());
                } catch (Exception ignored) {
                }
                resp = err.toString();
            } finally {
                if (conn != null) conn.disconnect();
            }
            callback(cbId, resp);
        }).start();
    }

    private String readStream(InputStream is) {
        if (is == null) return "";
        StringBuilder sb = new StringBuilder();
        try (BufferedReader br = new BufferedReader(new InputStreamReader(is, "UTF-8"))) {
            String line;
            while ((line = br.readLine()) != null) sb.append(line);
        } catch (Exception ignored) {
        }
        return sb.toString();
    }

    /** 把结果回调给 JS（在主线程执行 evaluateJavascript） */
    private void callback(final String cbId, final String resp) {
        webView.post(() -> {
            try {
                String js = "window.__apiDispatch(" + JSONObject.quote(cbId) + ","
                        + JSONObject.quote(resp) + ")";
                webView.evaluateJavascript(js, null);
            } catch (Exception ignored) {
            }
        });
    }

    // ---------------- 12306 直连查询（无需服务器）----------------

    /**
     * 前端"立即查询/余票看板"调用：直连 12306 查真实余票，结果异步回调 JS。
     * 回调格式与后端 /tasks/{id}/latest 一致：{"result":{...},"logs":[]}，
     * 这样前端 renderDetail 无需改动数据结构即可显示真实车次。
     */
    @JavascriptInterface
    public void query12306(final String fromCode, final String toCode, final String date, final String cbId) {
        new Thread(() -> {
            org.json.JSONObject result = Ticket12306.query(fromCode, toCode, date);
            org.json.JSONObject wrapper = new org.json.JSONObject();
            try {
                wrapper.put("result", result);
                wrapper.put("logs", new org.json.JSONArray());
            } catch (Exception ignored) {
            }
            callback(cbId, wrapper.toString());
        }).start();
    }

    // ---------------- 保活服务 / 通知 / 权限 ----------------

    @JavascriptInterface
    public boolean isMonitoring() {
        try {
            ActivityManager am = (ActivityManager) activity.getSystemService(Context.ACTIVITY_SERVICE);
            for (ActivityManager.RunningServiceInfo info : am.getRunningServices(Integer.MAX_VALUE)) {
                if (MonitorService.class.getName().equals(info.service.getClassName())) return true;
            }
        } catch (Exception ignored) {
        }
        return false;
    }

    @JavascriptInterface
    public void startMonitor() {
        activity.runOnUiThread(() -> {
            BootReceiver.setAutoStart(activity, true);
            requestNotificationPermissionIfNeeded();
            MonitorService.start(activity);
        });
    }

    @JavascriptInterface
    public void stopMonitor() {
        activity.runOnUiThread(() -> {
            BootReceiver.setAutoStart(activity, false);
            activity.stopService(new Intent(activity, MonitorService.class));
        });
    }

    @JavascriptInterface
    public void sendTestNotification() {
        activity.runOnUiThread(() -> {
            requestNotificationPermissionIfNeeded();
            // 不再因权限检测返回 false 而拦截：部分国产 ROM 上 canUseFullScreenIntent()
            // 检测不准（明明已授权却返回 false），导致点了测试通知却什么都不发生、
            // 看起来像"卡在自检过不去"。现在照常发送，检测结果只作为提示，不阻断。
            boolean fsi = canUseFullScreenIntent();
            // 延迟 5 秒发送，给用户时间锁屏：FullScreenIntent 只在屏幕锁定/熄灭时
            // 才会全屏弹出；亮屏时只会显示普通横幅，用户会误以为弹窗没生效。
            new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(() -> {
                NotificationHelper.sendAlert(activity, "🎫 发现余票（测试）",
                        fsi ? "这是一条测试提醒，真实有票时会这样全屏弹出！"
                            : "测试提醒已发出；若锁屏未弹窗，请到系统设置开启「全屏通知」权限");
            }, 5000);
        });
    }

    // ---------------- 演示弹窗开关 ----------------

    /** 演示模式下是否允许后台"模拟有票"弹窗。默认关闭，避免频繁打扰。 */
    @JavascriptInterface
    public boolean getDemoAlert() {
        return sp().getBoolean(KEY_DEMO_ALERT, false);
    }

    @JavascriptInterface
    public void setDemoAlert(boolean on) {
        sp().edit().putBoolean(KEY_DEMO_ALERT, on).apply();
    }

    /**
     * 前端把当前监控任务列表同步给原生，后台 TicketChecker 据此生成"贴合用户设定"的模拟提醒，
     * 而不是弹写死的随机车次。JSON 数组字符串。
     */
    @JavascriptInterface
    public void syncTasks(String json) {
        sp().edit().putString(KEY_DEMO_TASKS, json == null ? "[]" : json).apply();
    }

    /** 供后台读取同步过来的任务列表 */
    public static String getSyncedTasks(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(KEY_DEMO_TASKS, "[]");
    }


    /**
     * 逐项权限状态：通知权限 / 全屏通知权限 / 电池白名单。
     * 返回 JSON，前端据此"按项提示，设置好之后不再提示"。
     */
    @JavascriptInterface
    public String getPermissionStatus() {
        JSONObject o = new JSONObject();
        try {
            boolean notif;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                notif = activity.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                        == PackageManager.PERMISSION_GRANTED;
            } else {
                notif = true;
            }
            o.put("notification", notif);
            o.put("fullscreen", canUseFullScreenIntent());
            boolean battery = false;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                PowerManager pm = (PowerManager) activity.getSystemService(Context.POWER_SERVICE);
                battery = pm != null && pm.isIgnoringBatteryOptimizations(activity.getPackageName());
            }
            o.put("battery", battery);
        } catch (Exception e) {
            try { o.put("error", e.getMessage()); } catch (Exception ignored) {}
        }
        return o.toString();
    }

    /** 检测是否具备全屏通知权限（Android 14+ 只有通话/闹钟类应用默认有，其余需用户授权） */
    @JavascriptInterface
    public boolean canUseFullScreenIntent() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            NotificationManager nm = (NotificationManager) activity.getSystemService(Context.NOTIFICATION_SERVICE);
            return nm != null && nm.canUseFullScreenIntent();
        }
        return true; // Android 14 以下默认允许
    }

    /**
     * 自检诊断：把锁屏弹窗相关的所有关键状态一次性返回，便于精准定位问题。
     * 返回纯文本，前端直接展示/截图。
     */
    @JavascriptInterface
    public String getDiagnostics() {
        StringBuilder sb = new StringBuilder();
        try {
            sb.append("【系统】Android ").append(Build.VERSION.RELEASE)
                    .append(" (API ").append(Build.VERSION.SDK_INT).append(")\n");
            sb.append("【品牌机型】").append(Build.MANUFACTURER).append(" ")
                    .append(Build.MODEL).append("\n");

            // 1) 通知总权限（Android 13+）
            boolean notifGranted;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                notifGranted = activity.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                        == PackageManager.PERMISSION_GRANTED;
            } else {
                notifGranted = true;
            }
            sb.append("① 通知权限：").append(notifGranted ? "✅ 已开启" : "❌ 未开启（无法发任何通知）").append("\n");

            // 2) 全屏通知权限
            boolean fsi = canUseFullScreenIntent();
            sb.append("② 全屏通知权限：").append(fsi ? "✅ 已授予" : "❌ 未授予（锁屏不会全屏弹窗）").append("\n");
            if (!fsi) {
                sb.append("   ↳ 小米/红米手动开法：手机设置 → 应用设置 → 应用管理 → 余票提醒助手 → ")
                        .append("权限 → 全屏通知/全屏弹出，把它打开。\n");
                sb.append("   ↳ 若该页面没有此开关，请点通知设置页里的「通知设置」按钮由 App 直达专用页。\n");
            }


            // 3) 提醒渠道是否存在 + 重要性
            NotificationManager nm = (NotificationManager) activity.getSystemService(Context.NOTIFICATION_SERVICE);
            String chInfo;
            if (nm == null) {
                chInfo = "❌ 通知服务不可用";
            } else {
                NotificationChannel ch = nm.getNotificationChannel("channel_alert_v2");
                if (ch == null) {
                    chInfo = "❌ 渠道不存在（版本可能未更新）";
                } else {
                    int imp = ch.getImportance();
                    String impStr = imp >= NotificationManager.IMPORTANCE_HIGH ? "高（可弹窗）"
                            : imp == NotificationManager.IMPORTANCE_DEFAULT ? "默认（可能不弹全屏）"
                            : "低/关闭（❌ 不会弹窗）";
                    chInfo = "重要性 " + imp + " · " + impStr + " · 锁屏可见"
                            + ch.getLockscreenVisibility();
                }
            }
            sb.append("③ 提醒渠道：").append(chInfo).append("\n");

            // 4) 后台服务是否运行
            boolean serviceRunning = false;
            ActivityManager am = (ActivityManager) activity.getSystemService(Context.ACTIVITY_SERVICE);
            if (am != null) {
                for (ActivityManager.RunningServiceInfo info : am.getRunningServices(200)) {
                    if (MonitorService.class.getName().equals(info.service.getClassName())) {
                        serviceRunning = true;
                        break;
                    }
                }
            }
            sb.append("④ 后台服务：").append(serviceRunning ? "✅ 运行中" : "○ 未运行（测试通知不依赖服务）").append("\n");

            // 5) 电池优化白名单
            boolean batteryIgnored = false;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                PowerManager pm = (PowerManager) activity.getSystemService(Context.POWER_SERVICE);
                batteryIgnored = pm != null && pm.isIgnoringBatteryOptimizations(activity.getPackageName());
            }
            sb.append("⑤ 电池白名单：").append(batteryIgnored ? "✅ 已加入" : "○ 未加入（锁屏久可能被冻结）");

        } catch (Exception e) {
            sb.append("诊断异常：").append(e.getMessage());
        }
        return sb.toString();
    }

    /**
     * 打开全屏通知（全屏 intent / 锁屏弹窗）授权页。
     * ★ 重要修复：Android 14+ 官方 action 是
     *   Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT =
     *   "android.settings.action.MANAGE_APP_USE_FULL_SCREEN_INTENT"
     *   旧代码误写成 "android.settings.MANAGE_FULL_SCREEN_INTENT_SETTINGS"（不存在），
     *   在小米/HyperOS 上 startActivity 抛异常 → 回退到普通通知页 → 用户永远找不到全屏开关。
     * 这里按"官方→常见 ROM 变体→应用通知页→应用详情页"依次尝试，只要有一个能起来就用。
     */
    @JavascriptInterface
    public void openNotificationSettings() {
        activity.runOnUiThread(() -> {
            // 1) Android 14+ 全屏 intent 专用开关（正确 action）
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                String[] fsActions = {
                        "android.settings.action.MANAGE_APP_USE_FULL_SCREEN_INTENT", // 官方正确值
                        "android.settings.MANAGE_APP_USE_FULL_SCREEN_INTENT",        // 部分 ROM 变体
                        "android.settings.MANAGE_FULL_SCREEN_INTENT_SETTINGS"        // 旧值兜底
                };
                for (String action : fsActions) {
                    try {
                        Intent i = new Intent(action);
                        i.setData(Uri.parse("package:" + activity.getPackageName()));
                        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                        if (i.resolveActivity(activity.getPackageManager()) != null) {
                            activity.startActivity(i);
                            return;
                        }
                    } catch (Exception ignored) {
                    }
                }
            }
            // 2) 退而求其次：应用通知设置页（用户可在这里找"锁屏通知/悬浮通知"）
            try {
                Intent i = new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS);
                i.putExtra(Settings.EXTRA_APP_PACKAGE, activity.getPackageName());
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                activity.startActivity(i);
                return;
            } catch (Exception ignored) {
            }
            // 3) 再兜底：应用详情页
            try {
                Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
                i.setData(Uri.parse("package:" + activity.getPackageName()));
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                activity.startActivity(i);
            } catch (Exception ignored) {
            }
        });
    }


    /** 一次性引导：通知权限 + 电池优化白名单 + 自启动设置页 */
    @JavascriptInterface
    public void requestPermissions() {
        activity.runOnUiThread(() -> {
            requestNotificationPermissionIfNeeded();
            // 电池优化白名单
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                PowerManager pm = (PowerManager) activity.getSystemService(Context.POWER_SERVICE);
                if (pm != null && !pm.isIgnoringBatteryOptimizations(activity.getPackageName())) {
                    try {
                        Intent i = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
                        i.setData(Uri.parse("package:" + activity.getPackageName()));
                        activity.startActivity(i);
                        return;
                    } catch (Exception ignored) {
                    }
                }
            }
            // 兜底：打开应用详情页，让用户手动开自启动
            try {
                Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
                i.setData(Uri.parse("package:" + activity.getPackageName()));
                activity.startActivity(i);
            } catch (Exception ignored) {
            }
        });
    }

    @JavascriptInterface
    public void backOrExit() {
        activity.runOnUiThread(activity::finish);
    }

    private void requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                && activity.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            activity.requestPermissions(
                    new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, 1);
        }
    }
}

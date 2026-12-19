package com.demo.ticketmonitor;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.text.SimpleDateFormat;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Locale;
import java.util.Random;
import java.util.Set;

/**
 * 查票逻辑（正式版）：
 * - 配置了服务器地址：读取后端已缓存的真实查询结果（/tasks + /tasks/{id}/latest），
 *   按"出发时段 + 关注席别 + 非暂停"判断有票，并做当天车次去重避免刷屏。
 *   APK 不直接请求 12306，避免机房/手机 IP 被风控，查票统一由后端调度。
 * - 未配置服务器：退回演示数据，保证已验证过的后台保活/通知链路仍可用。
 */
public class TicketChecker {

    public static class Result {
        public final boolean hasTicket;   // 是否查到余票
        public final String summary;      // 给人看的摘要

        Result(boolean hasTicket, String summary) {
            this.hasTicket = hasTicket;
            this.summary = summary;
        }
    }

    private static final String PREFS = "apk_config";
    private static final String KEY_SERVER = "server_url";
    private static final String KEY_TOKEN = "token";

    // 当天已提醒过的车次（trainCode），避免同一车次反复推送
    private static final Set<String> ALERTED = Collections.synchronizedSet(new HashSet<String>());

    private final Context ctx;
    private final Random random = new Random();
    private int round = 0;

    public TicketChecker(Context ctx) {
        this.ctx = ctx;
    }

    Result check() {
        SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String base = sp.getString(KEY_SERVER, "");
        if (base == null || base.trim().isEmpty()) {
            return checkDemo();
        }
        try {
            return checkServer(base.trim(), sp.getString(KEY_TOKEN, ""));
        } catch (Exception e) {
            String msg = e.getMessage() == null ? "网络异常" : e.getMessage();
            return new Result(false, "[" + now() + "] 查询服务器失败：" + msg);
        }
    }

    /** 服务器模式：读后端缓存结果，真实判断有票 */
    private Result checkServer(String base, String token) throws Exception {
        String tasksJson = httpGet(base, "/tasks", token);
        JSONObject tasksObj = new JSONObject(tasksJson);
        JSONArray tasks = tasksObj.optJSONArray("tasks");
        if (tasks == null || tasks.length() == 0) {
            return new Result(false, "[" + now() + "] 服务器暂无监控任务");
        }

        String today = new SimpleDateFormat("yyyyMMdd", Locale.getDefault()).format(new Date());
        int checked = 0, newTicket = 0;
        StringBuilder found = new StringBuilder();

        for (int i = 0; i < tasks.length(); i++) {
            JSONObject t = tasks.getJSONObject(i);
            if (!t.optBoolean("enabled", true)) continue;
            String id = t.optString("id");
            String label = t.optString("from_name", "") + "→" + t.optString("to_name", "");
            String start = t.optString("start_time", "");
            String end = t.optString("end_time", "");
            JSONObject seats = t.optJSONObject("seats");

            String latestJson = httpGet(base, "/tasks/" + id + "/latest", token);
            JSONObject lo = new JSONObject(latestJson);
            JSONObject r = lo.optJSONObject("result");
            if (r == null || r.optBoolean("error", false)) continue;
            JSONArray trains = r.optJSONArray("trains");
            if (trains == null) continue;

            for (int j = 0; j < trains.length(); j++) {
                JSONObject tr = trains.getJSONObject(j);
                if (tr.optBoolean("paused", false)) continue;
                checked++;
                String dep = tr.optString("start_time", "");
                if (!inWindow(dep, start, end)) continue;
                JSONObject seatMap = tr.optJSONObject("seat_map");
                if (seatMap == null || seats == null) continue;

                String hit = null;
                Iterator<String> keys = seats.keys();
                while (keys.hasNext()) {
                    String name = keys.next();
                    if (!seats.optBoolean(name, false)) continue;
                    String v = seatMap.optString(name, "");
                    if (isAvailable(v)) { hit = name + ":" + v; break; }
                }
                if (hit == null) continue;

                String code = tr.optString("train_code", "");
                String key = today + "_" + code + "_" + id;
                if (!ALERTED.add(key)) continue;   // 当天该车次已提醒过，跳过

                newTicket++;
                if (found.length() < 90) {
                    if (found.length() > 0) found.append("；");
                    found.append(code).append(" ").append(label).append(" ").append(hit);
                }
            }
        }

        String summary = "[" + now() + "] 查 " + checked + " 趟 · " + newTicket + " 趟新有票"
                + (found.length() > 0 ? " · " + found : "");
        return new Result(newTicket > 0, summary);
    }

    /**
     * 本机模拟模式：读取前端同步过来的监控任务，基于用户真正设定的线路/席别/时段生成提醒，
     * 不再弹写死的随机车次（G101 北京南→上海虹桥 之类与用户任务无关的内容）。
     * 注意：不配服务器时 APK 无法直连 12306（风控+机房 IP 会被封），此处只能用模拟数据演示
     * 保活/通知链路；要查真实余票请在「我的」页配置后端服务器地址。
     */
    private Result checkDemo() {
        round++;
        boolean demoAlert = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getBoolean("demo_alert", false);

        // 读取前端同步过来的任务列表
        JSONArray tasks = new JSONArray();
        try {
            String json = JsBridge.getSyncedTasks(ctx);
            if (json != null && !json.trim().isEmpty()) tasks = new JSONArray(json);
        } catch (Exception ignored) {
        }

        // 只保留启用的任务
        JSONArray enabled = new JSONArray();
        for (int i = 0; i < tasks.length(); i++) {
            try {
                JSONObject t = tasks.getJSONObject(i);
                if (t.optBoolean("enabled", true)) enabled.put(t);
            } catch (Exception ignored) {
            }
        }
        if (enabled.length() == 0) {
            return new Result(false, "[" + now() + "] 本机模拟：尚无启用的监控任务，请先在「监控」页添加并开启任务");
        }

        // 轮转选中一个任务，车次/席别都贴合该任务
        // getJSONObject 会抛受检异常 JSONException，必须捕获，否则编译不过
        String from = "深圳北", to = "广州南", date = "", start = "", taskId = "";
        String seat = "二等座";
        try {
            JSONObject task = enabled.getJSONObject((round - 1) % enabled.length());
            from = task.optString("from_name", "深圳北");
            to = task.optString("to_name", "广州南");
            date = task.optString("train_date", "");
            start = task.optString("start_time", "");
            taskId = task.optString("id", "");
            seat = pickSeat(task.optJSONObject("seats"));
        } catch (Exception ignored) {
        }

        // 用任务字段生成相对稳定的车次号，避免每次都变
        int seed = (from + to + taskId).hashCode() & 0x7fffffff;

        String[] prefixes = {"G", "D", "C", "K"};
        String code = prefixes[seed % prefixes.length] + String.valueOf(100 + (seed % 8900));
        String depTime = start.length() >= 5 ? start : "07:00";

        boolean hasTicket = (seed + round) % 3 == 0;

        boolean shouldAlert = hasTicket && demoAlert;
        String summary;
        if (hasTicket) {
            summary = "[本机模拟 " + now() + "] " + code + " " + from + "→" + to
                    + " " + date + " " + depTime + "发 · " + seat + " 有票 ✅"
                    + (demoAlert ? "" : "（模拟弹窗已关，仅记录）");
        } else {
            summary = "[本机模拟 " + now() + "] 第" + round + "次查 " + from + "→" + to
                    + " " + code + " " + seat + " 无票";
        }
        return new Result(shouldAlert, summary);
    }

    /** 取用户勾选的第一个席别名 */
    private String pickSeat(JSONObject seats) {
        if (seats != null) {
            Iterator<String> keys = seats.keys();
            while (keys.hasNext()) {
                String k = keys.next();
                if (seats.optBoolean(k, false)) return k;
            }
        }
        return "二等座";
    }


    /** 出发时间是否落在设定时段内，支持跨午夜（如 21:00-03:00） */
    private boolean inWindow(String dep, String start, String end) {
        if (dep == null || dep.length() < 5 || start == null || start.length() < 5
                || end == null || end.length() < 5) return true;
        String d = dep.substring(0, 5);
        if (start.compareTo(end) <= 0) {
            return d.compareTo(start) >= 0 && d.compareTo(end) <= 0;
        }
        return d.compareTo(start) >= 0 || d.compareTo(end) <= 0;
    }

    /** 12306 有票判定：非 *、--、无、候补、空 */
    private boolean isAvailable(String v) {
        return v != null && !v.isEmpty() && !"*".equals(v) && !"--".equals(v)
                && !"无".equals(v) && !"候补".equals(v);
    }

    private String httpGet(String base, String path, String token) throws Exception {
        String urlStr = base.replaceAll("/+$", "") + path;
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setRequestMethod("GET");
        conn.setConnectTimeout(10000);
        conn.setReadTimeout(15000);
        if (token != null && !token.isEmpty()) {
            conn.setRequestProperty("Authorization", "Bearer " + token);
        }
        int code = conn.getResponseCode();
        InputStream is = (code >= 200 && code < 300) ? conn.getInputStream() : conn.getErrorStream();
        String resp = readStream(is);
        conn.disconnect();
        return (resp == null || resp.isEmpty()) ? "{}" : resp;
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

    private String now() {
        return new SimpleDateFormat("HH:mm", Locale.getDefault()).format(new Date());
    }
}

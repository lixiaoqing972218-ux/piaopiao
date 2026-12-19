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
            // 未配置服务器：直连 12306 查真实余票（无需服务器）
            return checkDirect12306();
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
     * 直连 12306 模式（无需服务器）：读取前端同步过来的监控任务，逐个真实查询 12306 余票，
     * 按用户设定的出发时段 + 关注席别判断有票，同一车次当天去重后弹窗。
     * 这与 Ticket12306.query() 共用同一套解析逻辑，前端"立即查询/看板"也用它，数据一致。
     */
    private Result checkDirect12306() {
        round++;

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
            return new Result(false, "[" + now() + "] 12306 直连：尚无启用的监控任务");
        }

        String today = new SimpleDateFormat("yyyyMMdd", Locale.getDefault()).format(new Date());
        int checked = 0, newTicket = 0;
        StringBuilder found = new StringBuilder();
        String lastErr = "";

        for (int i = 0; i < enabled.length(); i++) {
            JSONObject task = null;
            try { task = enabled.getJSONObject(i); } catch (Exception ignored) {}
            if (task == null) continue;

            String start = task.optString("start_time", "");
            String end = task.optString("end_time", "");
            String taskId = task.optString("id", "");
            JSONObject seats = task.optJSONObject("seats");

            // 真实查询 12306
            JSONObject latest = Ticket12306.queryForTask(task.toString());
            Object err = latest.opt("error");
            if (err != null && err != JSONObject.NULL) {
                lastErr = String.valueOf(err);
                continue;
            }
            JSONArray trains = latest.optJSONArray("trains");
            if (trains == null) continue;

            for (int j = 0; j < trains.length(); j++) {
                JSONObject tr = null;
                try { tr = trains.getJSONObject(j); } catch (Exception ignored) {}
                if (tr == null || tr.optBoolean("paused", false)) continue;
                String dep = tr.optString("start_time", "");
                checked++;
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
                String label = tr.optString("from_station", "") + "→" + tr.optString("to_station", "");
                String key = today + "_" + code + "_" + taskId;
                if (!ALERTED.add(key)) continue;   // 当天该车次已提醒过

                newTicket++;
                if (found.length() < 90) {
                    if (found.length() > 0) found.append("；");
                    found.append(code).append(" ").append(label).append(" ").append(hit);
                }
            }
        }

        String summary = "[" + now() + "] 12306 实时查 " + checked + " 趟 · " + newTicket + " 趟新有票"
                + (found.length() > 0 ? " · " + found : "")
                + (newTicket == 0 && !lastErr.isEmpty() ? "（最近错误：" + lastErr + "）" : "");
        return new Result(newTicket > 0, summary);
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

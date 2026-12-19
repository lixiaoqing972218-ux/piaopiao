package com.demo.ticketmonitor;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.CookieHandler;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.HttpURLConnection;
import java.net.URL;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * 12306 直连查票（无需服务器、无需登录）。
 * 流程：GET /otn/leftTicket/init 拿 cookie → GET /otn/leftTicket/queryG?... 带 cookie+UA+Referer 拿 JSON
 * → 解析 data.result（每条用 | 分隔）成 App 内部 /latest 结果结构，前端看板与后台监控共用。
 *
 * 实测依据（2026-12-19）：手机/家用网络带 cookie 可拿到真实余票；机房 IP 可能被风控。
 * 字段下标：3车次 6/7起终电报码 8/9发到时间 10历时 25商务 31一等 30二等 28硬卧 29硬座 26无座。
 */
public class Ticket12306 {

    private static final String UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
            + "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36";
    private static final String BASE = "https://kyfw.12306.cn";
    private static final String INIT = BASE + "/otn/leftTicket/init";
    private static final String REFERER = BASE + "/otn/leftTicket/init";

    // 用全局 CookieManager 自动维护 12306 的会话 cookie（比手工拼 Set-Cookie 可靠）
    static {
        try {
            CookieHandler.setDefault(new CookieManager(null, CookiePolicy.ACCEPT_ALL));
        } catch (Exception ignored) {
        }
    }

    private static long lastWarm = 0;

    /** 席别下标：名称 -> 12306 字段索引 */
    private static final String[][] SEATS = {
            {"商务座", "25"},
            {"特等座", "32"},
            {"一等座", "31"},
            {"二等座", "30"},
            {"软卧", "23"},
            {"硬卧", "28"},
            {"硬座", "29"},
            {"无座", "26"}
    };

    /** 预热 cookie：每 20 分钟访问一次 init，防止会话过期 */
    private static void ensureCookie() {
        long now = System.currentTimeMillis();
        if (now - lastWarm < 20 * 60 * 1000L && lastWarm != 0) return;
        try {
            HttpURLConnection conn = (HttpURLConnection) new URL(INIT).openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(10000);
            conn.setReadTimeout(15000);
            conn.setRequestProperty("User-Agent", UA);
            int code = conn.getResponseCode();
            InputStream is = (code >= 200 && code < 300) ? conn.getInputStream() : conn.getErrorStream();
            try {
                if (is != null) {
                    byte[] buf = new byte[4096];
                    while (is.read(buf) > 0) { /* 丢弃 init 页正文，只要 cookie */ }
                    is.close();
                }
            } catch (Exception ignored) {
            }
            conn.disconnect();
            lastWarm = now;
        } catch (Exception e) {
            // 预热失败不阻断，query 时仍会带已有 cookie 尝试
        }
    }

    /**
     * 主查询：返回对齐后端 /latest 的 result JSON。
     * 失败时 result 含 error 字段（字符串），成功时 error=JSONObject.NULL。
     */
    public static JSONObject query(String fromCode, String toCode, String date) {
        JSONObject out = new JSONObject();
        try {
            if (fromCode == null || fromCode.trim().length() < 3
                    || toCode == null || toCode.trim().length() < 3
                    || date == null || date.trim().length() < 10) {
                out.put("error", "任务缺少车站电报码或日期，请重新添加任务（从下拉选择车站）");
                return out;
            }
            out.put("label", fromCode + " → " + toCode + " · " + date);
            out.put("queried_at", new SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(new Date()));

            ensureCookie();
            String params = "leftTicketDTO.train_date=" + date.trim()
                    + "&leftTicketDTO.from_station=" + fromCode.trim()
                    + "&leftTicketDTO.to_station=" + toCode.trim()
                    + "&purpose_codes=ADULT";

            String body = httpGet(BASE + "/otn/leftTicket/queryG?" + params);
            JSONObject resp = new JSONObject(body);

            // 12306 偶尔变更接口路径：status=false 且返回 c_url 时，改用新路径重试一次
            String cUrl = resp.optString("c_url", "");
            if (!resp.optBoolean("status", false) && cUrl != null && !cUrl.isEmpty()) {
                String path = cUrl.startsWith("/") ? cUrl.substring(1) : cUrl;
                if (!path.equals("leftTicket/queryG")) {
                    body = httpGet(BASE + "/otn/" + path + "?" + params);
                    resp = new JSONObject(body);
                }
            }

            JSONObject data = resp.optJSONObject("data");
            if (data == null) {
                out.put("error", "12306 返回异常：" + safeMsg(resp));
                return out;
            }
            JSONArray result = data.optJSONArray("result");
            JSONObject map = data.optJSONObject("map");
            if (result == null) {
                out.put("error", "12306 无数据：" + safeMsg(resp));
                return out;
            }

            JSONArray trains = new JSONArray();
            int avail = 0, no = 0;
            for (int i = 0; i < result.length(); i++) {
                String row = result.optString(i, "");
                String[] p = row.split("\\|", -1);
                if (p.length < 32) continue;
                // 同城多站过滤：12306 按城市返回，只保留用户设定的精确起终点
                if (!fromCode.trim().equals(p[6]) || !toCode.trim().equals(p[7])) continue;

                JSONObject seatMap = new JSONObject();
                boolean anyAvail = false;
                for (String[] se : SEATS) {
                    int idx = Integer.parseInt(se[1]);
                    String v = idx < p.length ? p[idx] : "";
                    if (v == null || v.isEmpty()) continue;
                    try { seatMap.put(se[0], v); } catch (Exception ignored) {}
                    if (isAvailable(v)) anyAvail = true;
                }
                JSONObject tr = new JSONObject();
                tr.put("train_code", p[3]);
                tr.put("start_time", p[8]);
                tr.put("arrive_time", p[9]);
                tr.put("duration", p[10]);
                tr.put("from_station", map != null ? map.optString(p[6], p[6]) : p[6]);
                tr.put("to_station", map != null ? map.optString(p[7], p[7]) : p[7]);
                tr.put("has_ticket", anyAvail);
                tr.put("paused", false);
                tr.put("seat_map", seatMap);
                trains.put(tr);
                if (anyAvail) avail++; else no++;
            }

            out.put("error", JSONObject.NULL);
            out.put("raw_count", result.length());
            out.put("available_count", avail);
            out.put("no_count", no);
            out.put("paused_count", 0);
            out.put("trains", trains);
            out.put("source", "12306 实时");
        } catch (Exception e) {
            try {
                out.put("error", "查询失败：" + (e.getMessage() == null ? "网络异常" : e.getMessage()));
            } catch (Exception ignored) {
            }
        }
        return out;
    }

    /** 供后台读取任务 JSON 后查询，返回 result JSON（含 error） */
    public static JSONObject queryForTask(String taskJson) {
        String from = "", to = "", date = "";
        try {
            JSONObject t = new JSONObject(taskJson);
            from = t.optString("from_code", "");
            to = t.optString("to_code", "");
            date = t.optString("train_date", "");
        } catch (Exception ignored) {
        }
        return query(from, to, date);
    }

    private static String safeMsg(JSONObject resp) {
        String m = resp.optString("messages", "");
        if (m == null || m.isEmpty()) m = "status=" + resp.optBoolean("status", false);
        return m.length() > 40 ? m.substring(0, 40) : m;
    }

    private static boolean isAvailable(String v) {
        return v != null && !v.isEmpty() && !"*".equals(v) && !"--".equals(v)
                && !"无".equals(v) && !"候补".equals(v);
    }

    private static String httpGet(String urlStr) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setRequestMethod("GET");
        conn.setConnectTimeout(12000);
        conn.setReadTimeout(18000);
        conn.setRequestProperty("User-Agent", UA);
        conn.setRequestProperty("Referer", REFERER);
        conn.setRequestProperty("Accept", "application/json, text/javascript, */*; q=0.01");
        conn.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9");
        int code = conn.getResponseCode();
        InputStream is = (code >= 200 && code < 300) ? conn.getInputStream() : conn.getErrorStream();
        String resp = readStream(is);
        conn.disconnect();
        return resp == null ? "{}" : resp;
    }

    private static String readStream(InputStream is) {
        if (is == null) return "";
        StringBuilder sb = new StringBuilder();
        try (BufferedReader br = new BufferedReader(new InputStreamReader(is, "UTF-8"))) {
            String line;
            while ((line = br.readLine()) != null) sb.append(line);
        } catch (Exception ignored) {
        }
        return sb.toString();
    }
}

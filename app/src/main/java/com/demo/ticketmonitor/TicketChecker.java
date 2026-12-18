package com.demo.ticketmonitor;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.Random;

/**
 * 查票逻辑。
 *
 * 这是一个「验证 Demo」：用模拟数据证明「定时查票 → 判断有票 → 本地通知」这条链路能跑通，
 * 不涉及真实 12306 请求（真实接口涉及反爬、Cookie、验证码，验证机制通过后再接）。
 *
 * 想接真实查票时：把 check() 里的模拟部分换成 OkHttp/HttpURLConnection 请求
 * https://kyfw.12306.cn/otn/leftTicket/query... 并解析 result 字段即可，其余流程不用动。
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

    private static final String[] TRAINS = {"G101", "G102", "D301", "K105", "G6666"};
    private static final String[] ROUTES = {"北京南→上海虹桥", "深圳北→广州南", "杭州东→南京南"};
    private final Random random = new Random();
    private int round = 0;

    Result check() {
        round++;
        String train = TRAINS[random.nextInt(TRAINS.length)];
        String route = ROUTES[random.nextInt(ROUTES.length)];
        // 模拟：约每 4 次有 1 次查到余票，方便观察通知效果
        boolean hasTicket = random.nextInt(4) == 0;
        String time = new SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(new Date());

        String summary;
        if (hasTicket) {
            summary = String.format("[%s] %s %s 发现二等座 3 张 ✅", time, train, route);
        } else {
            summary = String.format("[%s] 第%d次查询：%s %s 无票", time, round, train, route);
        }
        return new Result(hasTicket, summary);
    }
}

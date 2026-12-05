package com.qt.couponauto;

import android.content.Context;
import android.content.SharedPreferences;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedList;
import java.util.List;
import java.util.Locale;

/** 配置项：全部走 SharedPreferences，界面改完立刻生效，不用重启服务 */
class Config {
    private static final String P = "coupon_auto";

    boolean enabled = false;
    String targetPkg = "";
    String buttonText = "立即领取";
    String couponHint = "兑换券";
    int maxTapPerCoupon = 3;

    static Config load(Context c) {
        SharedPreferences sp = c.getSharedPreferences(P, Context.MODE_PRIVATE);
        Config cfg = new Config();
        cfg.enabled = sp.getBoolean("enabled", false);
        cfg.targetPkg = sp.getString("pkg", "");
        cfg.buttonText = sp.getString("btn", "立即领取");
        cfg.couponHint = sp.getString("hint", "兑换券");
        cfg.maxTapPerCoupon = sp.getInt("maxTap", 3);
        return cfg;
    }

    static void save(Context c, Config cfg) {
        SharedPreferences.Editor e = c.getSharedPreferences(P, Context.MODE_PRIVATE).edit();
        e.putBoolean("enabled", cfg.enabled);
        e.putString("pkg", cfg.targetPkg == null ? "" : cfg.targetPkg);
        e.putString("btn", cfg.buttonText);
        e.putString("hint", cfg.couponHint);
        e.putInt("maxTap", cfg.maxTapPerCoupon);
        e.apply();
    }
}

/** 运行日志：内存环形缓冲，界面每秒取一次 */
class LogBus {
    private static final int MAX = 150;
    private static final LinkedList<String> LINES = new LinkedList<String>();
    private static final SimpleDateFormat FMT = new SimpleDateFormat("HH:mm:ss", Locale.CHINA);

    static void add(String msg) {
        synchronized (LINES) {
            LINES.addLast(FMT.format(new Date()) + "  " + msg);
            while (LINES.size() > MAX) {
                LINES.removeFirst();
            }
        }
    }

    static List<String> snapshot() {
        synchronized (LINES) {
            return new ArrayList<String>(LINES);
        }
    }

    static void clear() {
        synchronized (LINES) {
            LINES.clear();
        }
    }
}

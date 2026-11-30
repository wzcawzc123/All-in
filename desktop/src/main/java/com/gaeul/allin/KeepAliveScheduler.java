package com.gaeul.allin;

import android.content.Context;
import com.gaeul.allin.json.JSONObject;

/**
 * 桌面端替换件：Android 的 KeepAliveScheduler 是 AlarmManager 自检调度，
 * 桌面进程常驻，不需要它。这里返回与 Android 同形的 JSON，面板照常渲染。
 */
final class KeepAliveScheduler {
    private KeepAliveScheduler() {}

    public static JSONObject status(Context context) {
        JSONObject o = new JSONObject();
        try {
            o.put("scheduled", false);
            o.put("mode", "desktop");
            o.put("scheduledAt", 0);
            o.put("nextRequestedAt", 0);
            o.put("intervalSeconds", 0);
            o.put("lastCheckAt", 0);
            o.put("lastCheckAgeSeconds", -1);
            o.put("lastAlive", GatewayService.isRunning());
            o.put("lastCode", 0);
            o.put("reviveCount", 0);
            o.put("lastOutcome", "desktop");
            o.put("lastOutcomeAt", 0);
            o.put("lastErrorType", "");
            o.put("serviceRunning", GatewayService.isRunning());
        } catch (Throwable ignored) {
        }
        return o;
    }

    public static void tickNow(Context context) {
        // 桌面端进程常驻，手动自检没有可触发的东西。
    }
}
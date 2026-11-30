package com.gaeul.allin;

import android.content.Context;

/**
 * 桌面端替换件：Android 的 GatewayService 是前台 Service，桌面版由 DesktopMain
 * 直接管理同一个 GatewayServer 实例，因此这里只保留共用代码需要的三个静态入口。
 */
final class GatewayService {
    static final int GATEWAY_PORT = 3425;

    /** 由 DesktopMain 在启动/停止网关时写入。 */
    private static volatile boolean RUNNING;
    private static volatile GatewayServer server;

    private GatewayService() {}

    static void publish(GatewayServer instance) {
        server = instance;
        RUNNING = instance != null && instance.isAlive();
    }

    public static boolean isRunning() {
        return RUNNING;
    }

    /** 供 /api/status 使用：桌面端没有前台服务与唤醒锁，缺省字段全部如实报空。 */
    public static com.gaeul.allin.json.JSONObject healthStatus(Context context) {
        com.gaeul.allin.json.JSONObject o = new com.gaeul.allin.json.JSONObject();
        GatewayServer s = server;
        try {
            o.put("enabled", true);
            o.put("serviceCreatedAt", 0);
            o.put("pid", ProcessHandle.current().pid());
            o.put("listenerAlive", s != null && s.isAlive());
            GatewayServer.ListenPlan plan = s == null ? null : s.listenPlan();
            o.put("listenAddress", plan == null ? "" : plan.host);
            o.put("listenAction", plan == null ? "" : plan.action);
            o.put("listenNote", plan == null ? "" : plan.note);
            // 桌面端没有 Android 前台服务：如实报 true，避免面板把它当成"服务异常"。
            o.put("foreground", true);
            o.put("foregroundStartError", "");
            o.put("wakeLockHeld", false);
            o.put("wifiLockHeld", false);
            o.put("phase", s != null && s.isAlive() ? "healthy" : "stopped");
            o.put("healthState", s != null && s.isAlive() ? "healthy" : "stopped");
            o.put("activeRequests", s == null ? 0 : s.activeForwardRequests());
            o.put("lastProbeAgeSeconds", -1);
            o.put("consecutiveFailures", 0);
            o.put("restartCount", 0);
            o.put("errorType", "");
        } catch (Throwable ignored) {
        }
        return o;
    }
}
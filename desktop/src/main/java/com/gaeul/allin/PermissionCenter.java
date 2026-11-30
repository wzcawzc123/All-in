package com.gaeul.allin;

import android.content.Context;
import com.gaeul.allin.json.JSONArray;
import com.gaeul.allin.json.JSONObject;

/**
 * 桌面端替换件：Android 的权限中心围绕通知、后台保活、悬浮窗等系统权限，
 * 桌面端没有对应概念，统一报"不适用"，面板的对应区块据此显示为空。
 */
final class PermissionCenter {
    private PermissionCenter() {}

    public static JSONObject status(Context ctx) {
        JSONObject out = new JSONObject();
        try {
            out.put("desktop", true);
            out.put("rows", new JSONArray());
            out.put("notification", new JSONObject().put("known", false));
            out.put("background", new JSONObject().put("supported", false));
        } catch (Throwable ignored) {
        }
        return out;
    }

    public static boolean setAck(Context ctx, String target, boolean on) {
        return false;
    }
}
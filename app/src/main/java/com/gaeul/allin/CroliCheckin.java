package com.gaeul.allin;

import com.gaeul.allin.json.JSONArray;
import com.gaeul.allin.json.JSONObject;

import java.io.IOException;

/**
 * Croli 每日签到与额度读取。
 *
 * <p>签到走运营接口：{@code GET /credits/v1/ops/home} 找到 key=daily-checkin 的任务，
 * 已是 claimed 就按「今日已签到」返回；否则 {@code POST /credits/v1/ops/checkin {taskId}}。
 * 上游对重复领取是幂等的（返回 alreadyCheckedIn=true、creditsAwarded=0），所以重试安全。</p>
 *
 * <p>注意：Croli 的免费模型与签到接口是两套鉴权——签到用账号 JWT（Clerk），
 * 与聊天用的 csk_ 网关 Key 无关。聊天被设备签名拦住不影响签到。</p>
 */
final class CroliCheckin {
    static final String PROVIDER = "croli";

    private CroliCheckin() {}

    static JSONObject result(String outcome, String message) throws IOException {
        return new JSONObject().put("outcome", outcome).put("message", message);
    }

    /** 签到：先读 ops/home 判断今日状态，未领取才发领取请求。 */
    static JSONObject checkin(JSONObject account) throws IOException {
        String jwt = account == null ? "" : account.optString("jwt", "").trim();
        if (jwt.isEmpty()) return result("auth_required", "缺少 Croli 登录态，请重新登录");
        JSONObject home;
        try {
            home = CroliAuth.opsHome(jwt);
        } catch (IOException failure) {
            if (isAuthFailure(failure)) return result("auth_required", "Croli 登录态已失效，请重新登录");
            throw failure;
        }
        JSONObject task = findTask(home, "daily-checkin");
        if (task == null) return result("inactive", "当前账户没有每日签到任务");
        String status = task.optString("status", "");
        long taskId = task.optLong("id", 0L);
        if ("claimed".equals(status)) {
            return result("done", "今日已签到").put("credit", 0).put("unit", "credits")
                    .put("verified", true).put("dailyStatus", status)
                    .put("nextAt", task.optString("periodEndsAt", ""));
        }
        if (taskId <= 0) return result("ineligible", "签到任务缺少 id，无法领取");

        JSONObject response;
        try {
            response = CroliAuth.opsCheckin(jwt, taskId);
        } catch (IOException failure) {
            if (isAuthFailure(failure)) return result("auth_required", "Croli 登录态已失效，请重新登录");
            throw failure;
        }
        boolean already = response.optBoolean("alreadyCheckedIn", false);
        int awarded = response.optInt("creditsAwarded", 0);
        JSONObject streak = response.optJSONObject("streak");
        JSONObject out = new JSONObject()
                .put("unit", "credits")
                .put("verified", true)
                .put("dailyStatus", already ? "claimed" : "claimed")
                .put("nextAt", response.optString("nextResetAt", ""));
        if (streak != null) {
            out.put("streak", streak.optInt("current", 0));
            int nextBonusAt = streak.optInt("nextBonusAt", 0);
            if (nextBonusAt > 0) out.put("streakNextBonusAt", nextBonusAt)
                    .put("streakNextBonusCredits", streak.optInt("nextBonusCredits", 0));
        }
        if (already) return out.put("outcome", "done").put("credit", 0).put("message", "今日已签到");
        return out.put("outcome", "claimed").put("credit", awarded)
                .put("message", awarded > 0 ? "签到成功 +" + awarded + " 积分" : "签到已提交");
    }

    /** 只读状态：供面板展示「今日是否已签」。 */
    static JSONObject status(JSONObject account) throws IOException {
        String jwt = account == null ? "" : account.optString("jwt", "").trim();
        if (jwt.isEmpty()) return result("auth_required", "缺少 Croli 登录态");
        JSONObject home = CroliAuth.opsHome(jwt);
        JSONObject task = findTask(home, "daily-checkin");
        if (task == null) return result("inactive", "没有每日签到任务");
        String status = task.optString("status", "");
        boolean done = "claimed".equals(status);
        return new JSONObject()
                .put("outcome", done ? "done" : "available")
                .put("message", done ? "今日已签到" : "今日可签到")
                .put("dailyStatus", status)
                .put("dailyQuota", task.optInt("progress", 0) + "/" + task.optInt("target", 0))
                .put("nextAt", task.optString("periodEndsAt", ""));
    }

    /** 额度：把 balance + trial 映射成面板能显示的窗口。 */
    static JSONObject quota(JSONObject account) throws IOException {
        String jwt = account == null ? "" : account.optString("jwt", "").trim();
        if (jwt.isEmpty()) return new JSONObject();
        JSONObject balance = CroliAuth.balance(jwt);
        JSONObject out = new JSONObject()
                .put("unit", "credits")
                .put("scope", "account")
                .put("kind", "allowance")
                .put("remaining", balance.optDouble("balance", 0));
        JSONArray windows = new JSONArray();
        double total = balance.optDouble("balance", 0);
        windows.put(new JSONObject().put("name", "积分余额").put("unit", "credits")
                .put("total", total).put("remaining", total).put("aside", true));
        JSONObject trial = balance.optJSONObject("trial");
        if (trial != null && trial.optBoolean("active", false)) {
            double limit = trial.optDouble("dailyLimitCredits", 0);
            double remaining = trial.optDouble("remainingCredits", 0);
            JSONObject window = new JSONObject().put("name", "试用额度（每日）").put("unit", "credits")
                    .put("total", limit).put("remaining", remaining)
                    .put("resetAt", trial.optString("nextResetAt", ""))
                    .put("aside", false);
            windows.put(window);
        }
        out.put("windows", windows);
        return out;
    }

    private static JSONObject findTask(JSONObject home, String key) {
        JSONArray programs = home == null ? null : home.optJSONArray("programs");
        for (int i = 0; programs != null && i < programs.length(); i++) {
            JSONObject program = programs.optJSONObject(i);
            if (program == null) continue;
            JSONArray tasks = program.optJSONArray("tasks");
            for (int j = 0; tasks != null && j < tasks.length(); j++) {
                JSONObject task = tasks.optJSONObject(j);
                if (task != null && key.equals(task.optString("key", ""))) return task;
            }
        }
        return null;
    }

    private static boolean isAuthFailure(IOException failure) {
        String message = failure.getMessage() == null ? "" : failure.getMessage().toLowerCase(java.util.Locale.ROOT);
        return message.contains("401") || message.contains("登录态") || message.contains("unauthenticated")
                || message.contains("token");
    }
}

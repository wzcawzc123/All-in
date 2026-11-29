package com.gaeul.allin;

import com.gaeul.allin.json.JSONArray;
import com.gaeul.allin.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UnsupportedEncodingException;
import java.net.HttpURLConnection;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Croli 账户与网关凭据。
 *
 * <p>链路：Clerk OAuth 授权码 → access_token(JWT) → 用 JWT 调 relay/search 换出 csk_ 网关 Key。
 * 聊天只使用 csk_ Key（标准 OpenAI 兼容，端点 https://ds.croli.net/v1）；
 * 签到、额度、邀请使用 JWT 打 /credits 下的运营接口。</p>
 *
 * <p>凭据只保存在 provider 的 accounts 里；本类不做持久化。</p>
 */
public final class CroliAuth {
    public static final String GATEWAY_BASE = "https://ds.croli.net/v1";
    public static final String CREDITS_BASE = "https://ds.croli.net/credits";
    static final String RELAY_SEARCH = "https://api.croli.net/relay/api/relay/search";
    /** 登录可用的判据：这几个模型必须在免费资源里出现。 */
    static final String[] CORE_MODELS = {"DeepSeek-V4.1-Flash", "claude-opus-5.5", "gpt-6.1-sol"};
    private static final int MAX_BODY = 1 << 20;
    private static final String UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";

    private CroliAuth() {}

    /** 一个 Croli 账号：JWT 用于签到/额度，key 用于聊天。 */
    public static final class Credential {
        public final String jwt, refreshToken, key, uid, name;
        public final long expires;
        public Credential(String jwt, String refreshToken, String key, String uid, String name, long expires) {
            this.jwt = jwt == null ? "" : jwt;
            this.refreshToken = refreshToken == null ? "" : refreshToken;
            this.key = key == null ? "" : key;
            this.uid = uid == null ? "" : uid;
            this.name = name == null ? "" : name;
            this.expires = expires;
        }
        public boolean hasKey() { return !key.trim().isEmpty(); }
        public boolean hasJwt() { return !jwt.trim().isEmpty(); }
    }

    // ---- OAuth ----

    /** 授权码换 token，再换网关 Key。任何一步失败都抛 IOException（消息可直接展示）。 */
    public static Credential authorize(String code, String verifier, String redirectUri) throws IOException {
        if (code == null || code.trim().isEmpty()) throw new IOException("Croli 授权码为空");
        Map<String, String> form = new LinkedHashMap<>();
        form.put("grant_type", "authorization_code");
        form.put("code", code.trim());
        form.put("client_id", CroliAuthorizationFlow.CLIENT_ID);
        form.put("redirect_uri", redirectUri == null ? "" : redirectUri);
        form.put("code_verifier", verifier == null ? "" : verifier);
        JSONObject token = postForm(CroliAuthorizationFlow.TOKEN_URL, form);
        return fromToken(token, null);
    }

    /** 用 refresh_token 续期；返回的 Credential 会保留原 key。 */
    public static Credential refresh(Credential previous) throws IOException {
        if (previous == null || previous.refreshToken.trim().isEmpty())
            throw new IOException("Croli 刷新令牌缺失，请重新登录");
        Map<String, String> form = new LinkedHashMap<>();
        form.put("grant_type", "refresh_token");
        form.put("refresh_token", previous.refreshToken);
        form.put("client_id", CroliAuthorizationFlow.CLIENT_ID);
        JSONObject token = postForm(CroliAuthorizationFlow.TOKEN_URL, form);
        Credential next = fromToken(token, previous);
        if (next.uid.isEmpty() && !previous.uid.isEmpty())
            return new Credential(next.jwt, next.refreshToken, next.key, previous.uid, previous.name, next.expires);
        return next;
    }

    private static Credential fromToken(JSONObject token, Credential previous) throws IOException {
        if (token == null) throw new IOException("Croli 登录响应为空");
        String jwt = firstNonEmpty(token.optString("access_token", ""), token.optString("id_token", ""));
        if (jwt.isEmpty()) throw new IOException("Croli 登录未返回 access_token");
        String refresh = firstNonEmpty(token.optString("refresh_token", ""),
                previous == null ? "" : previous.refreshToken);
        long expiresIn = token.optLong("expires_in", 0);
        long expires = expiresIn > 0 ? System.currentTimeMillis() + expiresIn * 1000L : 0L;
        String uid = uidOf(jwt);
        String key = previous == null ? "" : previous.key;
        if (key.isEmpty()) key = relayKey(jwt);
        String name = previous == null ? "" : previous.name;
        if (name.isEmpty()) name = uid.isEmpty() ? "Croli 账号" : uid;
        return new Credential(jwt, refresh, key, uid, name, expires);
    }

    /** 用账号 JWT 在免费资源池里挑一把可用的网关 Key（端点必须是官方网关且覆盖核心模型）。 */
    public static String relayKey(String jwt) throws IOException {
        if (jwt == null || jwt.trim().isEmpty()) throw new IOException("Croli 登录态为空");
        JSONObject root = getJson(RELAY_SEARCH, jwt.trim());
        JSONArray resources = root == null ? null : root.optJSONArray("resources");
        if (resources == null) return "";
        String best = "";
        int bestMatches = -1;
        for (int i = 0; i < resources.length(); i++) {
            JSONObject resource = resources.optJSONObject(i);
            if (resource == null) continue;
            String key = firstNonEmpty(resource.optString("sk", ""), resource.optString("apiKey", ""));
            String endpoint = trimEnd(resource.optString("url", resource.optString("endpoint", "")));
            if (key.isEmpty() || !GATEWAY_BASE.equalsIgnoreCase(endpoint)) continue;
            JSONArray models = resource.optJSONArray("models");
            if (models == null || !coversCore(models)) continue;
            int matches = 0;
            for (int j = 0; j < models.length(); j++) if (isKnownModel(models.optString(j, ""))) matches++;
            if (matches > bestMatches) { bestMatches = matches; best = key; }
        }
        return best;
    }

    /** 只要资源里出现任意一个核心模型就认为可用——上游会调整模型名，判据不能绑死全集。 */
    private static boolean coversCore(JSONArray models) {
        for (String core : CORE_MODELS)
            for (int i = 0; i < models.length(); i++)
                if (core.equals(models.optString(i, ""))) return true;
        return models.length() > 0;
    }

    private static boolean isKnownModel(String id) {
        for (String core : CORE_MODELS) if (core.equals(id)) return true;
        return false;
    }

    /** 从 JWT 的 payload 里取 sub；解析失败返回空串。 */
    public static String uidOf(String jwt) {
        if (jwt == null) return "";
        String[] parts = jwt.split("\\.");
        if (parts.length < 2) return "";
        try {
            byte[] payload = java.util.Base64.getUrlDecoder().decode(parts[1]);
            JSONObject claims = new JSONObject(new String(payload, StandardCharsets.UTF_8));
            return firstNonEmpty(claims.optString("sub", ""), claims.optString("user_id", ""));
        } catch (Exception ignored) {
            return "";
        }
    }

    // ---- 运营接口（签到 / 额度） ----

    /** 运营主页：programs[].tasks[]，每日签到在 key=daily-checkin 的任务里。 */
    public static JSONObject opsHome(String jwt) throws IOException {
        return getJson(CREDITS_BASE + "/v1/ops/home", jwt);
    }

    /** 领取每日签到；返回 {alreadyCheckedIn, creditsAwarded, streak:{current,longest,nextBonusAt,nextBonusCredits}, nextResetAt}。 */
    public static JSONObject opsCheckin(String jwt, long taskId) throws IOException {
        JSONObject body = new JSONObject().put("taskId", taskId);
        return request(CREDITS_BASE + "/v1/ops/checkin", "POST",
                body.toString().getBytes(StandardCharsets.UTF_8), "application/json", jwt);
    }

    /** 额度：{balance, trial:{active,dailyLimitCredits,usedCredits,remainingCredits,...}}。 */
    public static JSONObject balance(String jwt) throws IOException {
        return getJson(CREDITS_BASE + "/v1/account/balance", jwt);
    }

    // ---- HTTP ----

    private static JSONObject postForm(String url, Map<String, String> form) throws IOException {
        StringBuilder body = new StringBuilder();
        for (Map.Entry<String, String> entry : form.entrySet()) {
            if (body.length() > 0) body.append('&');
            body.append(encode(entry.getKey())).append('=').append(encode(entry.getValue()));
        }
        return request(url, "POST", body.toString().getBytes(StandardCharsets.UTF_8),
                "application/x-www-form-urlencoded", "");
    }

    private static JSONObject getJson(String url, String bearer) throws IOException {
        return request(url, "GET", null, null, bearer);
    }

    private static JSONObject request(String url, String method, byte[] body, String contentType, String bearer) throws IOException {
        HttpURLConnection connection = NetworkPolicy.openHttp(url);
        try {
            connection.setRequestMethod(method);
            connection.setConnectTimeout(15000);
            connection.setReadTimeout(60000);
            connection.setInstanceFollowRedirects(false);
            connection.setRequestProperty("accept", "application/json");
            connection.setRequestProperty("user-agent", UA);
            if (!bearer.isEmpty()) connection.setRequestProperty("authorization", "Bearer " + bearer);
            if (contentType != null) connection.setRequestProperty("content-type", contentType);
            if (body != null && body.length > 0) {
                connection.setDoOutput(true);
                try (OutputStream out = connection.getOutputStream()) { out.write(body); }
            }
            int status = connection.getResponseCode();
            InputStream in = status >= 400 ? connection.getErrorStream() : connection.getInputStream();
            String text = read(in);
            if (status >= 400) {
                throw new IOException(errorText(status, text));
            }
            if (text.trim().isEmpty()) return new JSONObject();
            try {
                return new JSONObject(text);
            } catch (Exception invalid) {
                throw new IOException("Croli 返回了无法解析的响应");
            }
        } finally {
            try { connection.disconnect(); } catch (Exception ignored) { }
        }
    }

    private static String errorText(int status, String body) {
        String message = "";
        try {
            JSONObject value = new JSONObject(body == null ? "{}" : body);
            message = firstNonEmpty(value.optString("error_description", ""),
                    value.optString("message", ""),
                    value.optString("error", ""));
        } catch (Exception ignored) {
        }
        if (message.isEmpty()) message = status == 401 ? "登录态已失效，请重新登录"
                : status == 403 ? "Croli 拒绝访问（可能需要重新授权）"
                : "Croli 接口返回 HTTP " + status;
        return message;
    }

    private static String read(InputStream in) throws IOException {
        if (in == null) return "";
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        byte[] chunk = new byte[4096];
        int n;
        while ((n = in.read(chunk)) != -1) {
            if (buffer.size() + n > MAX_BODY) throw new IOException("Croli 响应过大");
            buffer.write(chunk, 0, n);
        }
        return new String(buffer.toByteArray(), StandardCharsets.UTF_8);
    }

    private static String encode(String value) {
        try { return URLEncoder.encode(value == null ? "" : value, "UTF-8"); }
        catch (UnsupportedEncodingException impossible) { throw new IllegalStateException(impossible); }
    }

    private static String trimEnd(String value) {
        String out = value == null ? "" : value.trim();
        while (out.endsWith("/")) out = out.substring(0, out.length() - 1);
        return out;
    }

    private static String firstNonEmpty(String... values) {
        for (String value : values) if (value != null && !value.trim().isEmpty()) return value.trim();
        return "";
    }
}

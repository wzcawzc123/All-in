package com.gaeul.allin;

import com.gaeul.allin.json.JSONArray;
import com.gaeul.allin.json.JSONObject;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Offline unit tests for Doubao Work models, protocol, image signing, auth/quota, stream decoder, and registry wiring. */
public final class DoubaoWorkProtocolOfflineTest {
    private static void check(boolean cond, String msg) {
        if (!cond) throw new AssertionError(msg);
    }

    public static void main(String[] args) throws Exception {
        testModelsAndRates();
        testProtocolAndTools();
        testImageSniffAndSigning();
        testCookieAuthErrorsAndAllowance();
        testStreamDecoderModes();
        testRegistryIntegration();
        System.out.println("DoubaoWorkProtocolOfflineTest PASS");
    }

    private static void testModelsAndRates() throws Exception {
        check("auto".equals(DoubaoWorkModels.slugify("自动", "9")), "mode 9 -> auto");
        check("deepseek-v4-1-flash".equals(DoubaoWorkModels.slugify("DeepSeek", "person-deepseek-v4-1-flash-261017")), "stable id with date strip");
        check("kimi-k3-1-pro".equals(DoubaoWorkModels.slugify("Kimi", "person-kimi-k3-1-pro-261111")), "kimi stable id");
        check("glm-5-3-flash".equals(DoubaoWorkModels.slugify("GLM", "person-glm-5-3-flash-261111")), "glm stable id");

        DoubaoWorkModels.RateInfo r1 = DoubaoWorkModels.readRate(new JSONArray().put(new JSONObject().put("text", "限时优惠 0.01x")));
        check(r1.rate != null && Math.abs(r1.rate - 0.01) < 1e-6 && !r1.free, "0.01x parsed");
        DoubaoWorkModels.RateInfo r2 = DoubaoWorkModels.readRate(new JSONArray().put(new JSONObject().put("text", "０．８０倍")));
        check(r2.rate != null && Math.abs(r2.rate - 0.8) < 1e-6, "fullwidth 0.80倍 parsed");
        DoubaoWorkModels.RateInfo r3 = DoubaoWorkModels.readRate(new JSONArray().put(new JSONObject().put("text", "小额免费")));
        check(r3.rate == null && r3.free, "小额免费 parsed as free");

        // parseModels filters office mode & skips need_upgrade
        JSONObject apiPayload = new JSONObject().put("data", new JSONObject().put("menuConfV2",
                new JSONObject().put("mode_list", new JSONObject().put("item_list", new JSONArray()
                        .put(new JSONObject().put("default_conversation_mode", "normal").put("mode_id", "1")
                                .put("model_list", new JSONObject().put("item_list", new JSONArray()
                                        .put(new JSONObject().put("model_item_key", "skip-normal").put("name", "Skip")))))
                        .put(new JSONObject().put("default_conversation_mode", "office").put("mode_id", "3").put("agent_mode", 1)
                                .put("model_list", new JSONObject().put("item_list", new JSONArray()
                                        .put(new JSONObject().put("model_item_key", "person-deepseek-v4-1-flash-261017")
                                                .put("name", "DeepSeek V4.1 Flash").put("item_id", 10001)
                                                .put("conversation_mode_list", new JSONArray().put("office"))
                                                .put("reasoning_effort_config", new JSONObject().put("default_level", 5)
                                                        .put("option_list", new JSONArray()
                                                                .put(new JSONObject().put("level", 3))
                                                                .put(new JSONObject().put("level", 5))))
                                                .put("model_extra_params", new JSONObject().put("total_window_size", "300000"))
                                                .put("tag_list", new JSONArray().put(new JSONObject().put("text", "限时优惠 0.01x"))))
                                        .put(new JSONObject().put("model_item_key", "vip-only").put("name", "VIP")
                                                .put("subscribe_config", new JSONObject().put("need_upgrade", true))))))))));

        Map<String, DoubaoWorkModels.Entry> parsed = DoubaoWorkModels.parseModels(apiPayload);
        check(parsed != null && parsed.size() == 1 && parsed.containsKey("deepseek-v4-1-flash"), "office parse");
        check(!parsed.containsKey("vip-only"), "need_upgrade filtered");

        // SSR extraction
        String ssrHtml = "<html><script>window.__DATA__={\"foo\":1,\"modeSelectData\":{\"menuConfV2\":"
                + apiPayload.getJSONObject("data").getJSONObject("menuConfV2").toString()
                + "},\"bar\":2};</script></html>";
        Map<String, DoubaoWorkModels.Entry> ssrParsed = DoubaoWorkModels.parseSsrModels(ssrHtml);
        check(ssrParsed != null && ssrParsed.containsKey("deepseek-v4-1-flash"), "SSR parse");

        Map<String, DoubaoWorkModels.Entry> merged = DoubaoWorkModels.mergeCatalogs(parsed, DoubaoWorkModels.fallbackModels());
        check(merged.size() == 9, "merged 9 baseline models");
        DoubaoWorkModels.Selected sel = DoubaoWorkModels.selectModel(merged, "deepseek-v4-1-flash", "low");
        check(sel.level == 3 && "low".equals(sel.effort), "effort selection low=3");
        DoubaoWorkModels.Selected selFallback = DoubaoWorkModels.selectModel(merged, "deepseek-v4-1-flash", "unsupported");
        check(selFallback.level == 5 && "high".equals(selFallback.effort), "effort fallback to default");
    }

    private static void testProtocolAndTools() throws Exception {
        // 1. Plain single-turn chat sends raw text without JSON wrapper
        JSONObject simpleReq = new JSONObject()
                .put("model", "deepseek-v4-1-flash")
                .put("messages", new JSONArray().put(new JSONObject().put("role", "user").put("content", "你好世界")));
        DoubaoWorkProtocol.Prepared p1 = DoubaoWorkProtocol.prepareRequest(simpleReq, "deepseek-v4-1-flash");
        check("你好世界".equals(p1.prompt), "simple chat sends raw prompt without wrapper");
        check(!p1.toolsEnabled && !p1.structured, "no tools/structured");

        // 2. Multi-turn plain chat uses 用户：/助手：
        JSONObject multiReq = new JSONObject()
                .put("model", "deepseek-v4-1-flash")
                .put("messages", new JSONArray()
                        .put(new JSONObject().put("role", "user").put("content", "1+1"))
                        .put(new JSONObject().put("role", "assistant").put("content", "2"))
                        .put(new JSONObject().put("role", "user").put("content", "再加1")));
        DoubaoWorkProtocol.Prepared p2 = DoubaoWorkProtocol.prepareRequest(multiReq, "deepseek-v4-1-flash");
        check(p2.prompt.contains("用户：1+1") && p2.prompt.contains("助手：2") && p2.prompt.contains("用户：再加1"), "multi-turn plain text");

        // 3. Tool calling request wraps JSON + TOOL_INSTRUCTION + numeric effort
        JSONArray tools = new JSONArray().put(new JSONObject().put("type", "function")
                .put("function", new JSONObject().put("name", "get_weather")
                        .put("parameters", new JSONObject().put("type", "object"))));
        JSONObject toolReq = new JSONObject()
                .put("model", "deepseek-v4-1-flash")
                .put("reasoning_effort", 3)
                .put("tools", tools)
                .put("tool_choice", "auto")
                .put("messages", new JSONArray().put(new JSONObject().put("role", "user").put("content", "北京天气")));
        DoubaoWorkProtocol.Prepared p3 = DoubaoWorkProtocol.prepareRequest(toolReq, "deepseek-v4-1-flash");
        check(p3.toolsEnabled && "low".equals(p3.reasoningEffort), "tools enabled + numeric effort 3->low");
        check(p3.prompt.contains("工具传输协议") && p3.prompt.contains("get_weather"), "preamble + tools included");

        // 4. looksLikeToolJson & decided
        check(DoubaoWorkProtocol.decided("{") && DoubaoWorkProtocol.looksLikeToolJson("{\"tool_calls\":[]}"), "brace is tool json");
        check(!DoubaoWorkProtocol.decided("`") && !DoubaoWorkProtocol.decided("``") && DoubaoWorkProtocol.decided("```"), "fence waits for 3 backticks");
        check(DoubaoWorkProtocol.decided("好的") && !DoubaoWorkProtocol.looksLikeToolJson("好的，这是答案"), "prose is text");
        check(!DoubaoWorkProtocol.looksLikeToolJson("举例：{a:1}"), "example colon not tool json");

        // 5. decodeReply: fenced JSON, truncated salvage, unknown tool rejection
        JSONObject mOk = DoubaoWorkProtocol.decodeReply("```json\n{\"content\":\"查询中\",\"tool_calls\":[{\"name\":\"get_weather\",\"arguments\":{\"city\":\"北京\"}}]}\n```", p3);
        check("查询中".equals(mOk.optString("content")) && mOk.getJSONArray("tool_calls").length() == 1, "fenced tool reply decoded");
        JSONObject mSalvage = DoubaoWorkProtocol.decodeReply("{\"content\":\"正在查\",\"tool_calls\":[{\"name\":\"get_weather\",\"arguments\":{\"city\":\"上海\"}},{\"name\":\"get_weather\",\"arguments\":{\"city\":\"半截", p3);
        check(mSalvage.getJSONArray("tool_calls").length() == 1 && "正在查".equals(mSalvage.optString("content")), "truncated tool JSON salvaged");

        boolean rejectedUnknown = false;
        try {
            DoubaoWorkProtocol.decodeReply("{\"content\":\"\",\"tool_calls\":[{\"name\":\"evil_tool\",\"arguments\":{}}]}", p3);
        } catch (DoubaoWorkAuth.Failure f) {
            rejectedUnknown = f.status == 502 && "invalid_tool_response".equals(f.code);
        }
        check(rejectedUnknown, "unknown tool rejected with 502");

        // 6. Compaction triggers above SAFE_CHARS
        StringBuilder big = new StringBuilder();
        for (int i = 0; i < 15000; i++) big.append("abcdefghij1234567890");
        JSONObject bigReq = new JSONObject().put("model", "deepseek-v4-1-flash")
                .put("messages", new JSONArray()
                        .put(new JSONObject().put("role", "system").put("content", "sys"))
                        .put(new JSONObject().put("role", "user").put("content", big.toString())));
        DoubaoWorkProtocol.Prepared compacted = DoubaoWorkProtocol.prepareRequest(bigReq, "deepseek-v4-1-flash");
        check(compacted.promptTruncated && compacted.prompt.length() <= DoubaoWorkProtocol.MAX_CHARS, "oversized request compacted safely");

        // 7. Usage with real context_window_usage vs estimated
        JSONObject reported = new JSONObject().put("system_prompt", 4800).put("messages", 1200).put("tools", 300);
        JSONObject usage = DoubaoWorkProtocol.buildUsage(p1, "你好hello", reported);
        check(usage.getInt("prompt_tokens") == 6300 && usage.getInt("completion_tokens") > 0, "real context_window_usage applied");
    }

    private static void testImageSniffAndSigning() throws Exception {
        byte[] png = new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 0};
        DoubaoWorkImage.ImageInfo info = DoubaoWorkImage.sniff(png);
        check(info != null && "image/png".equals(info.mime) && "png".equals(info.format), "PNG sniff");
        String dataUrl = "data:image/png;base64," + Base64.getEncoder().encodeToString(png);
        byte[] loaded = DoubaoWorkImage.readImageBytes(dataUrl, null);
        check(loaded.length == png.length, "data URL loaded");
        check("imagex.bytedanceapi.com".equals(DoubaoWorkImage.trustedUploadHost("imagex.bytedanceapi.com", false)), "ImageX host approved");
        for (String region : new String[]{"hl", "lf", "lq", "x-hl", "x-lf", "x-lq"}) {
            String host = "tos-d-" + region + ".bytedancevod.com";
            check(host.equals(DoubaoWorkImage.trustedUploadHost(host, true)), "official TOS rotation accepted");
        }
        for (String host : new String[]{"unrelated.example", "localhost", "127.0.0.1", "imagex.bytedanceapi.com:443",
                "tos-d-lf.bytedancevod.com.example", "tos-d-lf.bytedancevod.com@unrelated.example", "other.bytedancevod.com"}) {
            try { DoubaoWorkImage.trustedUploadHost(host, true); throw new AssertionError("unexpected upload host acceptance"); }
            catch (DoubaoWorkAuth.Failure expected) { check("image_upload_failed".equals(expected.code), "untrusted upload host rejected"); }
        }
        for (String address : new String[]{"127.0.0.1", "192.168.10.1", "169.254.1.1", "100.64.1.1", "::1", "fc00::1"}) {
            try {
                DoubaoWorkImageSource.requirePublicAnswers(java.util.Arrays.asList(java.net.InetAddress.getByName("8.8.8.8"), java.net.InetAddress.getByName(address)));
                throw new AssertionError("unexpected non-public DNS acceptance");
            } catch (java.net.UnknownHostException expected) { check(true, "mixed DNS answer rejected"); }
        }
        okhttp3.HttpUrl origin = okhttp3.HttpUrl.get("https://example.org/image.png");
        check(DoubaoWorkImageSource.validateUrl(origin).isHttps(), "ordinary public HTTPS URL accepted");
        check("/new.png".equals(DoubaoWorkImageSource.resolveRedirect(origin, "/new.png").encodedPath()), "ordinary relative HTTPS redirect accepted");
        for (String location : new String[]{"http://example.org/image.png", "https://127.0.0.1/image.png", "https://user@example.org/image.png"}) {
            try { DoubaoWorkImageSource.resolveRedirect(origin, location); throw new AssertionError("unexpected redirect acceptance"); }
            catch (DoubaoWorkAuth.Failure expected) { check("unsafe_image_url".equals(expected.code), "unsafe redirect rejected"); }
        }
        try {
            DoubaoWorkImage.readImageBytes("http://127.0.0.1/image.png", null);
            throw new AssertionError("unexpected local image acceptance");
        } catch (DoubaoWorkAuth.Failure expected) { check("unsafe_image_url".equals(expected.code), "local source rejected before download"); }

        Map<String, String> q = new LinkedHashMap<>();
        q.put("Action", "ApplyImageUpload");
        q.put("Version", "2018-08-01");
        q.put("ServiceId", "svc");
        Map<String, String> h = DoubaoWorkImage.signS3V4("AKTEST", "SKTEST", "STOKEN",
                "GET", "imagex.bytedanceapi.com", "/", q, new byte[0], 1700000000000L);
        check(h.get("Authorization").startsWith("AWS4-HMAC-SHA256 Credential=AKTEST/"), "AWS4 header formatted");
        check("STOKEN".equals(h.get("x-amz-security-token")), "security token attached");
        check(DoubaoWorkImage.crc32Hex(png).length() == 8, "CRC32 8 hex chars");
    }

    private static void testCookieAuthErrorsAndAllowance() throws Exception {
        String norm = DoubaoWorkAuth.normalizeCookieHeader("Cookie: sessionid=abc123; ttwid=xyz; device_id=987654321");
        check(norm.contains("sessionid=abc123") && norm.contains("ttwid=xyz"), "cookie normalized");
        JSONObject info = DoubaoWorkAuth.clientInfoFromCookie(norm);
        check("987654321".equals(info.optString("deviceId")) && "xyz".equals(info.optString("ttwid")), "client info extracted");

        boolean missingRejected = false;
        try { DoubaoWorkAuth.normalizeCookieHeader("ttwid=only_this"); }
        catch (DoubaoWorkAuth.Failure f) { missingRejected = f.status == 400 && "invalid_cookie".equals(f.code); }
        check(missingRejected, "cookie without sessionid rejected");

        DoubaoWorkAuth.Failure f401 = DoubaoWorkAuth.mapUpstreamError(new JSONObject().put("code", 710012001L).put("msg", "expired"), 200);
        check(f401.status == 401 && f401.signInExpired, "710012001 -> 401");
        DoubaoWorkAuth.Failure fCap = DoubaoWorkAuth.mapUpstreamError(new JSONObject().put("code", 710022004L).put("msg", "verify"), 200);
        check(fCap.status == 403 && fCap.captchaRequired, "710022004 -> 403 captcha");
        DoubaoWorkAuth.Failure fRateCap = DoubaoWorkAuth.mapUpstreamError(new JSONObject().put("code", 710012004L)
                .put("extra", new JSONObject().put("decision", "{\"subtype\":\"captcha\"}")), 200);
        check(fRateCap.captchaRequired && "captcha_required".equals(fRateCap.code), "710012004 + decision -> captcha");

        JSONObject summary = new JSONObject().put("window_limit_section", new JSONObject()
                .put("window_limit_groups", new JSONArray().put(new JSONObject()
                        .put("feature_group_name", "对话")
                        .put("window_limits", new JSONArray().put(new JSONObject()
                                .put("window_type", "cycle")
                                .put("used_amount", 100)
                                .put("total_amount", 1000)
                                .put("end_time", 1800000000L))))));
        JSONObject ckDetail = new JSONObject().put("tasks", new JSONArray().put(new JSONObject()
                .put("campaign_code", "daily_signin").put("task_status", 2)
                .put("daily_checkin", new JSONObject().put("checked_in_today", false).put("continuous_days", 3)
                        .put("reward", new JSONObject().put("reward_amount", 200)))));
        JSONObject allowance = DoubaoWorkAuth.normalizeAllowance(null, summary, null, ckDetail, 1700000000000L);
        check(allowance.getDouble("remaining") == 900.0 && allowance.getDouble("total") == 1000.0, "allowance credits computed");
        check(allowance.getJSONArray("windows").length() == 2, "subscription + readonly checkin windows");
    }

    private static void testStreamDecoderModes() throws Exception {
        String sse = "event: SSE_ACK\n"
                + "data: {\"ack_client_meta\":{\"conversation_id\":\"778899\"}}\n\n"
                + "event: STREAM_CHUNK\n"
                + "data: {\"message_id\":\"m1\",\"patch_op\":[{\"patch_object\":1,\"patch_type\":2,\"patch_value\":{\"content_block\":[{\"block_id\":\"r1\",\"block_type\":10040,\"content\":{\"text_block\":{\"text\":\"思考中\"}}}]}}]}\n\n"
                + "event: STREAM_CHUNK\n"
                + "data: {\"message_id\":\"m1\",\"patch_op\":[{\"patch_object\":1,\"patch_type\":2,\"patch_value\":{\"content_block\":[{\"block_id\":\"t1\",\"block_type\":10000,\"content\":{\"text_block\":{\"text\":\"你好\"}}}]}}]}\n\n"
                + "event: CHUNK_DELTA\n"
                + "data: {\"text\":\"，豆包\"}\n\n"
                + "event: STREAM_CHUNK\n"
                + "data: {\"message_id\":\"m1\",\"patch_op\":[{\"patch_object\":50,\"patch_value\":{\"ext\":{\"context_window_usage\":\"{\\\"system_prompt\\\":1000,\\\"messages\\\":200}\"}}} ]}\n\n"
                + "event: SSE_REPLY_END\n"
                + "data: {\"end_type\":3}\n\n";

        DoubaoWorkProtocol.Prepared p = DoubaoWorkProtocol.prepareRequest(
                new JSONObject().put("model", "deepseek-v4-1-flash")
                        .put("messages", new JSONArray().put(new JSONObject().put("role", "user").put("content", "hi"))),
                "deepseek-v4-1-flash");
        final String[] capturedCid = {""};
        try (DoubaoWorkStream stream = new DoubaoWorkStream(
                new ByteArrayInputStream(sse.getBytes(StandardCharsets.UTF_8)), p, "doubao-work/deepseek-v4-1-flash",
                null, null, (cid, cap) -> capturedCid[0] = cid)) {
            JSONObject agg = stream.aggregate();
            JSONObject msg = agg.getJSONArray("choices").getJSONObject(0).getJSONObject("message");
            check("你好，豆包".equals(msg.getString("content")), "content aggregated");
            check("思考中".equals(msg.getString("reasoning_content")), "reasoning aggregated");
            check(agg.getJSONObject("usage").getInt("prompt_tokens") == 1200, "patch_object=50 real usage");
        }
        check("778899".equals(capturedCid[0]), "SSE_ACK conversation_id captured for cleanup");
    }

    private static void testRegistryIntegration() throws Exception {
        check(ProviderEndpointProbe.supports("doubao-work"), "endpoint probe supports doubao-work");
        check("doubao-work".equals(AccountTransferCodec.canonicalProvider("magpie-doubao-work-auth")), "canonical alias");
        check("doubao-work".equals(AccountTransferCodec.canonicalProvider("doubao")), "doubao alias");

        JSONObject meta = ModelBillingMetadata.normalize("doubao-work", new JSONObject().put("doubaoRate", 0.01));
        check(meta.has("billing") && Math.abs(meta.getDouble("multiplier") - 0.01) < 1e-6, "ModelBillingMetadata supports doubao-work");

        JSONObject cfg = new JSONObject()
                .put("server", new JSONObject().put("port", 3425))
                .put("providers", new JSONArray().put(new JSONObject()
                        .put("id", "doubao-work").put("name", "豆包工作").put("protocol", "doubao-work")
                        .put("enabled", true)
                        .put("models", new JSONArray().put("deepseek-v4-1-flash"))
                        .put("accounts", new JSONArray().put(new JSONObject()
                                .put("id", "acc_1").put("enabled", true).put("cookie", "sessionid=abc").put("token", "sessionid=abc")))));
        BackupConfigSchema.validate(cfg);
        JSONObject access = GatewayAccessCatalog.build(cfg, System.currentTimeMillis(), null);
        check(access.getJSONArray("models").length() == 1
                && "doubao-work/deepseek-v4-1-flash".equals(access.getJSONArray("models").getJSONObject(0).getString("id")),
                "GatewayAccessCatalog exposes doubao-work model");
    }
}

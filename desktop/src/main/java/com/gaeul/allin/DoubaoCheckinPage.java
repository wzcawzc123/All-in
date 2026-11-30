package com.gaeul.allin;

import android.content.Context;
import com.gaeul.allin.json.JSONObject;

/**
 * 桌面端替换件：豆包签到依赖 Android WebView 打开官方活动页并注入 JS 探测。
 * 桌面端没有 WebView 通道，直接给出明确的失败原因（面板会照常显示"签到不可用"）。
 */
final class DoubaoCheckinPage implements DoubaoCheckin.Page {
    private static final String REASON = "桌面版暂不支持豆包网页签到（需要 Android WebView），请在手机 App 内签到";

    DoubaoCheckinPage(Context context) {
        // 保持与 Android 版一致的构造签名；没有需要初始化的资源。
    }

    @Override
    public DoubaoCheckin.State open(JSONObject account) {
        return unsupported();
    }

    @Override
    public DoubaoCheckin.State click() {
        return unsupported();
    }

    @Override
    public DoubaoCheckin.State observe() {
        return unsupported();
    }

    @Override
    public void close() {
        // 无资源可释放。
    }

    private static DoubaoCheckin.State unsupported() {
        DoubaoCheckin.State state = new DoubaoCheckin.State();
        state.failure = true;
        state.message = REASON;
        return state;
    }
}
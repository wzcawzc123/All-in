package com.gaeul.allin;

import android.util.Log;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import me.friwi.jcefmaven.CefAppBuilder;
import me.friwi.jcefmaven.MavenCefAppHandlerAdapter;
import org.cef.CefApp;
import org.cef.CefClient;
import org.cef.browser.CefBrowser;
import org.cef.browser.CefFrame;
import org.cef.handler.CefLoadHandlerAdapter;

/**
 * 冒烟测试：无显示环境下验证"面板能在桌面 Chromium 里真正加载出来"。
 *
 * 渲染走离屏模式（JCEF OSR），把加载结果与页面标题打到 stdout，供 CI/构建机断言。
 * 不参与打包发布。
 */
final class SmokeMain {
    private SmokeMain() {}

    static void run(File dataDir, String url, int seconds) throws Exception {
        CefAppBuilder builder = new CefAppBuilder();
        builder.setInstallDir(new File(dataDir, "jcef"));
        builder.addJcefArgs("--disable-gpu");
        builder.addJcefArgs("--disable-dev-shm-usage");
        builder.addJcefArgs("--no-sandbox");
        String smokeExtra = System.getenv("ALLIN_JCEF_ARGS");
        if (smokeExtra != null) for (String a : smokeExtra.trim().split("\\s+")) if (!a.isEmpty()) builder.addJcefArgs(a);
        builder.setAppHandler(new MavenCefAppHandlerAdapter() {
            @Override
            public void stateHasChanged(org.cef.CefApp.CefAppState state) {
                Log.i("Smoke", "cef state " + state);
            }
        });
        CefApp app = builder.build();
        Log.i("Smoke", "cef ready " + app.getVersion());

        CefClient client = app.createClient();
        final Object done = new Object();
        final List<String> events = new ArrayList<>();
        final String[] title = {""};
        client.addDisplayHandler(new org.cef.handler.CefDisplayHandlerAdapter() {
            @Override
            public void onTitleChange(CefBrowser browser, String newTitle) {
                synchronized (title) { title[0] = newTitle; }
            }
        });
        client.addLoadHandler(new CefLoadHandlerAdapter() {
            @Override
            public void onLoadEnd(CefBrowser browser, CefFrame frame, int httpStatusCode) {
                if (frame != null && frame.isMain()) {
                    events.add("loadEnd http=" + httpStatusCode + " url=" + browser.getURL());
                    synchronized (done) { done.notifyAll(); }
                }
            }

            @Override
            public void onLoadError(CefBrowser browser, CefFrame frame, ErrorCode errorCode,
                                    String errorText, String failedUrl) {
                if (frame != null && frame.isMain()) {
                    events.add("loadError " + errorCode + " " + errorText + " " + failedUrl);
                    synchronized (done) { done.notifyAll(); }
                }
            }
        });

        // 离屏渲染：不需要真窗口，也能跑完整页面脚本。
        CefBrowser browser = client.createBrowser(url, false, true);
        long deadline = System.currentTimeMillis() + seconds * 1000L;
        synchronized (done) {
            while (events.isEmpty() && System.currentTimeMillis() < deadline) {
                done.wait(1000);
            }
        }
        // 给页面脚本留时间跑一次 /api/status
        Thread.sleep(4000);
        System.out.println("SMOKE_EVENTS=" + events);
        System.out.println("SMOKE_URL=" + browser.getURL());
        String loadedTitle;
        synchronized (title) { loadedTitle = title[0]; }
        System.out.println("SMOKE_TITLE=" + loadedTitle);
        System.out.println("SMOKE_OK=" + (loadedTitle != null && !loadedTitle.trim().isEmpty()));
        try { client.dispose(); } catch (Throwable ignored) { }
        try { CefApp.getInstance().dispose(); } catch (Throwable ignored) { }
    }
}
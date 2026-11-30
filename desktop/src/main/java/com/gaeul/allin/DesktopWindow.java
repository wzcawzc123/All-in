package com.gaeul.allin;

import android.util.Log;

import java.awt.BorderLayout;
import java.awt.Dimension;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import javax.swing.JFrame;
import javax.swing.SwingUtilities;
import javax.swing.WindowConstants;

import me.friwi.jcefmaven.CefAppBuilder;
import org.cef.CefApp;
import org.cef.CefClient;
import org.cef.browser.CefBrowser;

/**
 * 面板窗口：内嵌 Chromium（JCEF）套一个 Swing 真窗口。
 *
 * JCEF 初始化失败（缺原生库、下载不到）时自动退回系统 Edge/Chrome 的 --app 独立窗口，
 * 保证"双击能打开面板"这条底线不丢。
 */
final class DesktopWindow implements Runnable {
    private static final String TAG = "AllInDesktop";

    private final String title;
    private final String url;
    private final File dataDir;
    private final Runnable onExit;
    private volatile JFrame frame;

    DesktopWindow(String title, String url, File dataDir, Runnable onExit) {
        this.title = title;
        this.url = url;
        this.dataDir = dataDir;
        this.onExit = onExit;
    }

    @Override
    public void run() {
        CefApp app = null;
        try {
            app = startCef();
        } catch (Throwable failure) {
            Log.w(TAG, "JCEF unavailable (" + failure.getMessage() + "), falling back to system browser window");
        }
        if (app == null) {
            if (ShellOpen.appWindow(url)) {
                SystemTraySupport.install(title, url, onExit);
                return;
            }
            ShellOpen.browser(url);
            return;
        }
        showSwingWindow(app);
    }

    private CefApp startCef() throws Exception {
        CefAppBuilder builder = new CefAppBuilder();
        builder.setInstallDir(new File(dataDir, "jcef"));
        builder.addJcefArgs("--disable-gpu-shader-disk-cache");
        builder.addJcefArgs("--background-color=0x1b1d21");
        // 容器/受限环境没有可写的 /dev/shm 时，Chromium 会直接 FATAL；Windows 上该参数被忽略。
        builder.addJcefArgs("--disable-dev-shm-usage");
        // Chromium 在 root 身份或容器里无法建立沙箱，会以 exit code 28 直接退出；
        // 这类环境补 --no-sandbox。普通 Windows 用户不需要也不走这条。
        if (isUnprivilegedContainer()) builder.addJcefArgs("--no-sandbox");
        // 调试/受限显示环境（无 GPU 的 Xvfb、远程桌面）可用 ALLIN_JCEF_ARGS 追加参数，例如 --disable-gpu
        String extra = System.getenv("ALLIN_JCEF_ARGS");
        if (extra != null && !extra.trim().isEmpty()) {
            for (String arg : extra.trim().split("\\s+")) {
                if (!arg.isEmpty()) builder.addJcefArgs(arg);
            }
        }
        CefApp app = builder.build();
        Log.i(TAG, "JCEF ready: " + app.getVersion());
        return app;
    }

    private static boolean isUnprivilegedContainer() {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (os.contains("win")) return false;
        return "root".equals(System.getProperty("user.name", ""));
    }

    private void showSwingWindow(CefApp app) {
        CefClient client = app.createClient();
        CefBrowser browser = client.createBrowser(url, false, false);
        Runnable show = () -> {
            JFrame window = new JFrame(title);
            window.setDefaultCloseOperation(WindowConstants.HIDE_ON_CLOSE);
            window.setLayout(new BorderLayout());
            window.add(browser.getUIComponent(), BorderLayout.CENTER);
            window.setMinimumSize(new Dimension(900, 620));
            window.setSize(new Dimension(1180, 820));
            window.setLocationRelativeTo(null);
            IconSupport.applyWindowIcon(window);
            window.addWindowListener(new java.awt.event.WindowAdapter() {
                @Override
                public void windowClosing(java.awt.event.WindowEvent e) {
                    // 关窗不退网关：缩到托盘，双击托盘图标重新显示。
                    if (SystemTraySupport.available()) {
                        window.setVisible(false);
                    } else {
                        dispose(app, window);
                    }
                }
            });
            frame = window;
            window.setVisible(true);
            SystemTraySupport.install(title, url, () -> dispose(app, window), () -> {
                if (frame != null) {
                    SwingUtilities.invokeLater(() -> { frame.setVisible(true); frame.toFront(); });
                }
            });
        };
        if (SwingUtilities.isEventDispatchThread()) show.run();
        else SwingUtilities.invokeLater(show);
    }

    private void dispose(CefApp app, JFrame window) {
        try { window.dispose(); } catch (Throwable ignored) { }
        SystemTraySupport.remove();
        try { CefApp.getInstance().dispose(); } catch (Throwable ignored) { }
        if (onExit != null) onExit.run();
        System.exit(0);
    }

    /** 用系统浏览器以独立窗口方式打开面板（不依赖内嵌 Chromium）。 */
    static final class ShellOpen {
        private ShellOpen() {}

        static boolean appWindow(String url) {
            List<String> candidates = browserCandidates();
            for (String exe : candidates) {
                if (run(exe, "--app=" + url, "--window-size=1180,820")) return true;
            }
            return false;
        }

        static boolean browser(String url) {
            try {
                if (java.awt.Desktop.isDesktopSupported()
                        && java.awt.Desktop.getDesktop().isSupported(java.awt.Desktop.Action.BROWSE)) {
                    java.awt.Desktop.getDesktop().browse(java.net.URI.create(url));
                    return true;
                }
            } catch (Throwable ignored) {
            }
            List<String> candidates = browserCandidates();
            for (String exe : candidates) {
                if (run(exe, url)) return true;
            }
            return false;
        }

        private static List<String> browserCandidates() {
            String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
            List<String> out = new ArrayList<>();
            if (os.contains("win")) {
                String pf = System.getenv("ProgramFiles(X86)");
                String pf64 = System.getenv("ProgramFiles");
                String local = System.getenv("LOCALAPPDATA");
                if (pf64 != null) {
                    out.add(pf64 + "\\Microsoft\\Edge\\Application\\msedge.exe");
                    out.add(pf64 + "\\Google\\Chrome\\Application\\chrome.exe");
                }
                if (pf != null) {
                    out.add(pf + "\\Microsoft\\Edge\\Application\\msedge.exe");
                    out.add(pf + "\\Google\\Chrome\\Application\\chrome.exe");
                }
                if (local != null) {
                    out.add(local + "\\Microsoft\\Edge\\Application\\msedge.exe");
                    out.add(local + "\\Google\\Chrome\\Application\\chrome.exe");
                }
                out.add("msedge");
                out.add("chrome");
            } else {
                out.add("google-chrome");
                out.add("chromium");
                out.add("chromium-browser");
                out.add("microsoft-edge");
            }
            return out;
        }

        private static boolean run(String exe, String... args) {
            if (exe == null) return false;
            List<String> cmd = new ArrayList<>();
            cmd.add(exe);
            for (String a : args) cmd.add(a);
            try {
                new ProcessBuilder(cmd).start();
                return true;
            } catch (Throwable ignored) {
                return false;
            }
        }
    }
}
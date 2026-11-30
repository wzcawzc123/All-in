package com.gaeul.allin;

import android.util.Log;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.channels.FileLock;
import java.util.Locale;

/**
 * All In 桌面版入口（Windows）。
 *
 * 职责：准备数据目录 → 起 GatewayServer（与手机端同一套核心）→ 打开面板窗口。
 * 面板窗口优先内嵌 Chromium（JCEF）；不可用时退回系统 Edge/Chrome 的 --app 独立窗口。
 */
public final class DesktopMain {
    private static final String TAG = "AllInDesktop";
    private static final String APP_NAME = "All In";

    /** 当前进程使用的数据目录，供自启动命令行复用。 */
    private static volatile File activeDataDir;

    private DesktopMain() {}

    public static void main(String[] args) throws Exception {
        Cli cli = Cli.parse(args);
        File dataDir = resolveDataDir(cli.dataDir);
        activeDataDir = dataDir;
        if (!dataDir.isDirectory() && !dataDir.mkdirs() && !dataDir.isDirectory()) {
            fail("无法创建数据目录：" + dataDir);
            return;
        }
        Log.setSink(LogFile.install(dataDir));

        if (cli.autostart != null) {
            System.out.println("autostart " + cli.autostart + " -> " + DesktopAutostart.apply(cli.autostart));
            return;
        }

        // 单实例：同一个数据目录只允许一个网关进程持锁。
        FileLock instanceLock = acquireInstanceLock(dataDir);
        if (instanceLock == null) {
            if (!cli.headless) openExistingPanel();
            return;
        }

        DesktopContext context = new DesktopContext(dataDir);
        int port = cli.port > 0 ? cli.port : GatewayService.GATEWAY_PORT;
        GatewayServer.ListenPlan plan = GatewayServer.planListen(
                new File(context.getFilesDir(), "config.json"), port);
        GatewayServer server = new GatewayServer(context, plan);
        server.start(0, false);
        GatewayService.publish(server);
        String url = panelUrl(port);
        Log.i(TAG, "gateway listening on " + plan.host + ":" + plan.port + " panel=" + url);

        if (cli.smoke) {
            printStatus(plan, url, dataDir);
            SmokeMain.run(dataDir, url, 40);
            server.stop();
            System.exit(0);
            return;
        }

        if (cli.headless) {
            printStatus(plan, url, dataDir);
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                try { server.stop(); } catch (Throwable ignored) { }
            }));
            Thread.currentThread().join();
            return;
        }

        DesktopWindow window = new DesktopWindow(APP_NAME, url, dataDir, () -> {
            try { server.stop(); } catch (Throwable ignored) { }
            try { instanceLock.release(); } catch (Throwable ignored) { }
            try { instanceLock.channel().close(); } catch (Throwable ignored) { }
        });
        window.run();
        server.stop();
        instanceLock.release();
        instanceLock.channel().close();
    }

    /** 面板需要管理授权：桌面窗口没有原生桥，用 URL 片段传口令（与"复制管理链接"同一条路径）。 */
    private static String panelUrl(int port) {
        String credential = GatewayManagementCredential.get();
        String base = "http://127.0.0.1:" + port + "/";
        return credential.isEmpty() ? base : base + "#manage=" + credential;
    }

    private static void printStatus(GatewayServer.ListenPlan plan, String url, File dataDir) {
        System.out.println(APP_NAME + " desktop gateway");
        System.out.println("  listen : " + plan.host + ":" + plan.port);
        System.out.println("  data   : " + dataDir);
        System.out.println("  panel  : " + url);
    }

    static File dataDirectory() {
        File dir = activeDataDir;
        return dir != null ? dir : resolveDataDir(null);
    }

    private static File resolveDataDir(String override) {
        if (override != null && !override.trim().isEmpty()) return new File(override.trim()).getAbsoluteFile();
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        String home = System.getProperty("user.home", ".");
        if (os.contains("win")) {
            String appData = System.getenv("APPDATA");
            File base = (appData != null && !appData.trim().isEmpty()) ? new File(appData) : new File(home, "AppData/Roaming");
            return new File(base, APP_NAME);
        }
        if (os.contains("mac")) return new File(home, "Library/Application Support/" + APP_NAME);
        String xdg = System.getenv("XDG_CONFIG_HOME");
        File base = (xdg != null && !xdg.trim().isEmpty()) ? new File(xdg) : new File(home, ".config");
        return new File(base, "allin");
    }

    private static FileLock acquireInstanceLock(File dataDir) {
        File lockFile = new File(dataDir, "instance.lock");
        try {
            @SuppressWarnings("resource")
            RandomAccessFile raf = new RandomAccessFile(lockFile, "rw");
            FileLock lock = raf.getChannel().tryLock();
            if (lock == null) {
                raf.close();
                return null;
            }
            return lock;
        } catch (IOException busy) {
            Log.w(TAG, "instance lock unavailable: " + busy.getMessage());
            return null;
        }
    }

    /** 第二个实例只看面板；已在运行的网关照常服务。 */
    private static void openExistingPanel() {
        String url = "http://127.0.0.1:" + GatewayService.GATEWAY_PORT + "/";
        if (SystemTraySupport.available()) SystemTraySupport.notifyRunning();
        if (!DesktopWindow.ShellOpen.browser(url)) System.out.println(APP_NAME + " 已在运行：" + url);
    }

    private static void fail(String message) {
        System.err.println(message);
    }

    /** 极简命令行：--headless / --data-dir <path>。 */
    private static final class Cli {
        boolean headless;
        boolean smoke;
        String autostart;
        String dataDir;
        int port;

        static Cli parse(String[] args) {
            Cli cli = new Cli();
            for (int i = 0; i < args.length; i++) {
                String a = args[i];
                if ("--headless".equals(a) || "-h".equals(a)) cli.headless = true;
                else if ("--smoke".equals(a)) cli.smoke = true;
                else if ("--autostart".equals(a) && i + 1 < args.length) cli.autostart = args[++i];
                else if (a.startsWith("--autostart=")) cli.autostart = a.substring("--autostart=".length());
                else if ("--data-dir".equals(a) && i + 1 < args.length) cli.dataDir = args[++i];
                else if (a.startsWith("--data-dir=")) cli.dataDir = a.substring("--data-dir=".length());
                else if ("--port".equals(a) && i + 1 < args.length) cli.port = parseInt(args[++i]);
                else if (a.startsWith("--port=")) cli.port = parseInt(a.substring("--port=".length()));
            }
            return cli;
        }

        private static int parseInt(String raw) {
            try {
                return Integer.parseInt(raw.trim());
            } catch (Throwable ignored) {
                return 0;
            }
        }
    }

    /** 日志落盘到数据目录，便于用户排查（控制台输出保留在 stderr）。 */
    private static final class LogFile {
        static java.io.PrintStream install(File dataDir) {
            File logs = new File(dataDir, "logs");
            if (!logs.isDirectory()) logs.mkdirs();
            File target = new File(logs, "desktop.log");
            try {
                java.io.PrintStream out = new java.io.PrintStream(
                        new java.io.FileOutputStream(target, true), true, "UTF-8");
                return out;
            } catch (Throwable ignored) {
                return System.err;
            }
        }
    }
}
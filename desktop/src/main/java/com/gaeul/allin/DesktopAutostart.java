package com.gaeul.allin;

import android.util.Log;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 开机自启（仅 Windows）：写 HKCU\Software\Microsoft\Windows\CurrentVersion\Run。
 *
 * 用 reg.exe 而不是 JNA，避免为一件小事引入注册表调用；失败一律如实返回 false，
 * 由调用方提示用户，不静默假装成功。
 */
final class DesktopAutostart {
    private static final String TAG = "AllInDesktop";
    private static final String RUN_KEY = "HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Run";
    private static final String VALUE_NAME = "AllInDesktop";

    private DesktopAutostart() {}

    static boolean supported() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    }

    /** 当前是否已登记自启。 */
    static boolean enabled() {
        if (!supported()) return false;
        String output = reg("query", RUN_KEY, "/v", VALUE_NAME);
        return output != null && output.contains(VALUE_NAME);
    }

    /** 处理 --autostart 参数，返回给用户看的一句话。 */
    static String apply(String request) {
        String mode = request.trim().toLowerCase(Locale.ROOT);
        if (!supported()) return "当前平台不支持（仅 Windows 可用）";
        switch (mode) {
            case "on":
            case "enable":
                return set(true) ? "已开启（登录 Windows 后自动启动）" : "开启失败：写入注册表未生效";
            case "off":
            case "disable":
                return set(false) ? "已关闭" : "关闭失败：注册表项仍在";
            case "status":
            case "":
                return enabled() ? "已开启" : "未开启";
            default:
                return "未知参数：" + request + "（可用 on / off / status）";
        }
    }

    /** 写入或删除自启项；返回是否确实达到目标状态。 */
    static boolean set(boolean on) {
        if (!supported()) return false;
        if (!on) {
            reg("delete", RUN_KEY, "/v", VALUE_NAME, "/f");
            return !enabled();
        }
        String command = launchCommand();
        if (command == null) {
            Log.w(TAG, "无法确定自启动命令行");
            return false;
        }
        reg("add", RUN_KEY, "/v", VALUE_NAME, "/t", "REG_SZ", "/d", command, "/f");
        return enabled();
    }

    /** 复现本进程的启动方式，供注册表项使用。 */
    private static String launchCommand() {
        try {
            String javaHome = System.getProperty("java.home", "");
            if (javaHome.isEmpty()) return null;
            File javaw = new File(new File(javaHome, "bin"), "javaw.exe");
            if (!javaw.isFile()) javaw = new File(new File(javaHome, "bin"), "java.exe");
            String classpath = System.getProperty("java.class.path", "");
            if (classpath.isEmpty()) return null;
            StringBuilder cmd = new StringBuilder();
            cmd.append('"').append(javaw.getAbsolutePath()).append('"');
            cmd.append(" -Xmx1024m -cp \"").append(classpath).append('"');
            cmd.append(" com.gaeul.allin.DesktopMain");
            cmd.append(" --data-dir \"").append(DesktopMain.dataDirectory()).append('"');
            return cmd.toString();
        } catch (Throwable failure) {
            Log.w(TAG, "构造自启动命令失败: " + failure.getMessage());
            return null;
        }
    }

    private static String reg(String... args) {
        List<String> cmd = new ArrayList<>();
        cmd.add("reg.exe");
        for (String a : args) cmd.add(a);
        try {
            Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
            String out = new String(p.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            if (!p.waitFor(8, java.util.concurrent.TimeUnit.SECONDS)) {
                p.destroyForcibly();
                return null;
            }
            return out;
        } catch (Throwable failure) {
            Log.w(TAG, "reg.exe 调用失败: " + failure.getMessage());
            return null;
        }
    }
}
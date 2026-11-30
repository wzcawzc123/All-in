package android.util;

import java.io.PrintStream;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/**
 * 桌面端日志：写到标准错误，并同时由 DesktopMain 安装的 tee 转发到日志文件。
 *
 * 参数与返回值和 Android 保持一致（返回字节数），使共用代码无需区分平台。
 */
public final class Log {
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("HH:mm:ss.SSS");
    private static volatile PrintStream sink = System.err;

    private Log() {}

    public static void setSink(PrintStream target) {
        sink = target == null ? System.err : target;
    }

    private static int write(String level, String tag, String message) {
        String line = LocalDateTime.now().format(STAMP) + " " + level + "/" + tag + ": " + message;
        sink.println(line);
        return message == null ? 0 : message.length();
    }

    private static int write(String level, String tag, String message, Throwable error) {
        int n = write(level, tag, message);
        if (error != null) error.printStackTrace(sink);
        return n;
    }

    public static int v(String tag, String msg) { return write("V", tag, msg); }
    public static int d(String tag, String msg) { return write("D", tag, msg); }
    public static int i(String tag, String msg) { return write("I", tag, msg); }
    public static int w(String tag, String msg) { return write("W", tag, msg); }
    public static int e(String tag, String msg) { return write("E", tag, msg); }

    public static int v(String tag, String msg, Throwable tr) { return write("V", tag, msg, tr); }
    public static int d(String tag, String msg, Throwable tr) { return write("D", tag, msg, tr); }
    public static int i(String tag, String msg, Throwable tr) { return write("I", tag, msg, tr); }
    public static int w(String tag, String msg, Throwable tr) { return write("W", tag, msg, tr); }
    public static int e(String tag, String msg, Throwable tr) { return write("E", tag, msg, tr); }
}
package android.system;

/**
 * 桌面端占位：网关里所有 Os.* 调用都被 {@code isAndroidRuntime(...)} 守卫，
 * 桌面 JVM 永不到达。这里保留同名方法只为让共用代码编译通过。
 */
public final class Os {
    private Os() {}

    public static java.io.FileDescriptor open(String path, int flags, int mode) {
        throw new UnsupportedOperationException("android.system.Os is not available on desktop JVM");
    }

    public static void fsync(java.io.FileDescriptor fd) {
        throw new UnsupportedOperationException("android.system.Os is not available on desktop JVM");
    }

    public static void close(java.io.FileDescriptor fd) {
        throw new UnsupportedOperationException("android.system.Os is not available on desktop JVM");
    }

    public static String readlink(String path) throws java.io.IOException {
        throw new UnsupportedOperationException("android.system.Os is not available on desktop JVM");
    }
}
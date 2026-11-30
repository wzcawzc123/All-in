package android.os;

/**
 * 桌面端 Build：让共用的设备指纹逻辑拿到稳定值。
 *
 * SDK_INT 报 Android 14（34）——网关里所有 ">= 26" 之类的能力判断在桌面都成立，
 * 与手机端主流机型的路径一致，避免走老的兼容分支。
 */
public final class Build {
    private Build() {}

    public static final String MODEL = "AllIn Desktop";
    public static final String BRAND = "AllIn";
    public static final String MANUFACTURER = "AllIn";
    public static final String DEVICE = "desktop";
    public static final String PRODUCT = "allin-desktop";
    public static final String[] SUPPORTED_ABIS = {desktopAbi()};

    public static final class VERSION {
        private VERSION() {}

        public static final int SDK_INT = 34;
        public static final String RELEASE = "desktop";
    }

    private static String desktopAbi() {
        String arch = System.getProperty("os.arch", "").toLowerCase(java.util.Locale.ROOT);
        if (arch.contains("aarch64") || arch.contains("arm64")) return "arm64-v8a";
        if (arch.contains("x86_64") || arch.contains("amd64")) return "x86_64";
        return arch;
    }
}
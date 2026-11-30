package android.content.pm;

/** 桌面端占位：网关只用 ApplicationInfo.uid 做 /proc 自查，桌面端走不到。 */
public class ApplicationInfo {
    public int uid = -1;
    public String packageName = "com.gaeul.allin";
}
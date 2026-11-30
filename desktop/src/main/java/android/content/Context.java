package android.content;

import android.content.res.AssetManager;

/**
 * 桌面端最小 Context 实现。
 *
 * 网关核心只用到这里声明的方法：私有数据目录与 assets 读取。Android 端用真实
 * Context，桌面端由 DesktopContext 继承本类提供实现。
 */
public abstract class Context {
    public abstract java.io.File getFilesDir();

    public abstract AssetManager getAssets();

    public abstract android.content.pm.ApplicationInfo getApplicationInfo();

    public String getPackageName() {
        return "com.gaeul.allin";
    }
}

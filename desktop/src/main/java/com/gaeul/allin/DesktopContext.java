package com.gaeul.allin;

import android.content.Context;
import android.content.res.AssetManager;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;

/**
 * 桌面端 Context：私有数据目录 = 用户数据目录下的 data/，assets 从 jar 内 classpath 读取。
 *
 * 与 Android 端相同的文件布局（config.json / watchdog.json / gateway-management-credential …）
 * 由核心代码自己建立，这里只负责给出目录。
 */
final class DesktopContext extends Context {
    private final File filesDir;
    private final AssetManager assets = new ClasspathAssets();

    DesktopContext(File dataDir) {
        this.filesDir = new File(dataDir, "data");
        if (!filesDir.isDirectory() && !filesDir.mkdirs() && !filesDir.isDirectory()) {
            throw new IllegalStateException("cannot create data directory: " + filesDir);
        }
    }

    @Override
    public File getFilesDir() {
        return filesDir;
    }

    @Override
    public AssetManager getAssets() {
        return assets;
    }

    @Override
    public android.content.pm.ApplicationInfo getApplicationInfo() {
        // 桌面端没有 /proc 冻结标记可查（selfFreezeFlag 会因路径不存在返回 -1）。
        return new android.content.pm.ApplicationInfo();
    }

    /** 从 jar 内打包的 assets/ 读取；app/src/main/assets 已在构建期并入资源根。 */
    private static final class ClasspathAssets extends AssetManager {
        @Override
        public InputStream open(String fileName) throws IOException {
            if (fileName == null) throw missing("null");
            String path = fileName.startsWith("/") ? fileName.substring(1) : fileName;
            InputStream in = DesktopContext.class.getClassLoader().getResourceAsStream(path);
            if (in == null) throw new FileNotFoundException("asset not found: " + fileName);
            return in;
        }
    }
}
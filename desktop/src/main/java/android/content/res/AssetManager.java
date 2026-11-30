package android.content.res;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;

/**
 * 桌面端 AssetManager：从 classpath 读取打包进来的 app/src/main/assets 资源。
 */
public abstract class AssetManager {
    public abstract InputStream open(String fileName) throws IOException;

    /** 与 Android 一致的缺失语义，便于共用调用方。 */
    protected static FileNotFoundException missing(String name) {
        return new FileNotFoundException("asset not found: " + name);
    }
}
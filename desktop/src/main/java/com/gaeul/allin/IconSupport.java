package com.gaeul.allin;

import java.awt.Image;
import java.awt.Toolkit;
import java.net.URL;
import javax.swing.ImageIcon;
import javax.swing.JFrame;

/** 窗口图标：优先用打包进 jar 的 icon.png（构建期由桌面图标生成）。 */
final class IconSupport {
    private static final String[] CANDIDATES = {"icon-256.png", "icon.png"};

    private IconSupport() {}

    static Image load() {
        ClassLoader loader = IconSupport.class.getClassLoader();
        for (String name : CANDIDATES) {
            URL url = loader.getResource(name);
            if (url == null) continue;
            try {
                Image image = Toolkit.getDefaultToolkit().getImage(url);
                if (image != null) return image;
            } catch (Throwable ignored) {
            }
            try {
                return new ImageIcon(url).getImage();
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    static void applyWindowIcon(JFrame frame) {
        Image image = load();
        if (image != null) frame.setIconImage(image);
    }
}
package com.gaeul.allin;

import java.awt.Image;
import java.awt.MenuItem;
import java.awt.PopupMenu;
import java.awt.SystemTray;
import java.awt.TrayIcon;
import java.awt.event.ActionListener;

/**
 * 托盘图标：关窗后网关继续跑，双击托盘重新打开面板。
 *
 * 托盘不可用（部分精简 Windows 环境）时全部方法退化为空操作。
 */
final class SystemTraySupport {
    private static TrayIcon icon;

    private SystemTraySupport() {}

    static boolean available() {
        try {
            return SystemTray.isSupported();
        } catch (Throwable ignored) {
            return false;
        }
    }

    static synchronized void install(String title, String url, Runnable exit) {
        install(title, url, exit, null);
    }

    static synchronized void install(String title, String url, Runnable exit, Runnable reopen) {
        if (!available() || icon != null) return;
        try {
            Image image = IconSupport.load();
            if (image == null) return;
            TrayIcon tray = new TrayIcon(image, title);
            tray.setImageAutoSize(true);
            PopupMenu menu = new PopupMenu();

            MenuItem open = new MenuItem("打开面板");
            open.addActionListener(e -> {
                if (reopen != null) reopen.run();
                else DesktopWindow.ShellOpen.browser(url);
            });
            menu.add(open);

            if (DesktopAutostart.supported()) {
                final MenuItem autostart = new MenuItem(autostartLabel());
                autostart.addActionListener(e -> {
                    boolean target = !DesktopAutostart.enabled();
                    if (DesktopAutostart.set(target)) {
                        autostart.setLabel(autostartLabel());
                    }
                });
                menu.add(autostart);
                menu.addSeparator();
            }

            MenuItem quit = new MenuItem("退出（停止网关）");
            quit.addActionListener(e -> {
                remove();
                if (exit != null) exit.run();
                System.exit(0);
            });
            menu.add(quit);

            tray.setPopupMenu(menu);
            if (reopen != null) {
                tray.addActionListener(e -> reopen.run());
            }
            SystemTray.getSystemTray().add(tray);
            icon = tray;
        } catch (Throwable ignored) {
        }
    }

    private static String autostartLabel() {
        return DesktopAutostart.enabled() ? "开机自启：开" : "开机自启：关";
    }

    static synchronized void remove() {
        TrayIcon current = icon;
        icon = null;
        if (current == null) return;
        try {
            SystemTray.getSystemTray().remove(current);
        } catch (Throwable ignored) {
        }
    }

    /** 第二个实例启动时提示"已在运行"。 */
    static void notifyRunning() {
        if (!available()) return;
        try {
            Image image = IconSupport.load();
            TrayIcon tray = new TrayIcon(image, "All In 已在运行", null);
            tray.setImageAutoSize(true);
            SystemTray.getSystemTray().add(tray);
            tray.displayMessage("All In", "网关已在后台运行，面板已在浏览器打开。", TrayIcon.MessageType.INFO);
            new Thread(() -> {
                try {
                    Thread.sleep(4000);
                } catch (InterruptedException ignored) {
                }
                try {
                    SystemTray.getSystemTray().remove(tray);
                } catch (Throwable ignored) {
                }
            }, "tray-notice").start();
        } catch (Throwable ignored) {
        }
    }

    static synchronized void addAction(ActionListener listener) {
        if (icon != null) icon.addActionListener(listener);
    }
}
package com.nigtm.desktop;

import com.nigtm.desktop.core.AppEnv;
import com.nigtm.desktop.core.Catalog;
import com.nigtm.desktop.core.Prefs;
import com.nigtm.desktop.ui.MainWindow;
import com.nigtm.desktop.ui.Theme;
import com.nigtm.desktop.ui.UI;

import javax.imageio.ImageIO;
import javax.swing.*;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.File;

/** 程序入口；--shot 用于离屏渲染截图自测。 */
public final class App {
    public static void main(String[] args) {
        // Windows 上 Java 默认不读取系统代理，公告/更新/Civitai/模型下载需要它。
        System.setProperty("java.net.useSystemProxies", "true");
        System.setProperty("awt.useSystemAAFontSettings", "on");
        System.setProperty("swing.aatext", "true");
        UI.applyGlobalDefaults();
        AppEnv.init();
        Prefs.load();
        Catalog.load();
        com.nigtm.desktop.core.HistoryStore.load();

        SwingUtilities.invokeLater(() -> {
            MainWindow win = new MainWindow();
            win.setVisible(true);
            String shotDir = arg(args, "--shot");
            String selfTest = arg(args, "--selftest");
            if (selfTest != null) {
                new Thread(() -> {
                    try { Thread.sleep(900); } catch (InterruptedException ignored) {}
                    com.nigtm.desktop.core.Catalog.Model ready = null;
                    for (com.nigtm.desktop.core.Catalog.Model m : com.nigtm.desktop.core.Catalog.models) {
                        if (!m.npu && m.ready()) { ready = m; break; }
                    }
                    if (ready != null) {
                        final com.nigtm.desktop.core.Catalog.Model rm = ready;
                        try {
                            SwingUtilities.invokeAndWait(() -> {
                                win.openGenerate(rm);
                                win.validate();
                                win.generateScreen.demoRun();
                            });
                            Thread.sleep(2600);
                            SwingUtilities.invokeAndWait(() -> capture((JComponent) win.getContentPane(), new File(selfTest, "generating.png")));
                            Thread.sleep(7000);
                            SwingUtilities.invokeAndWait(() -> capture((JComponent) win.getContentPane(), new File(selfTest, "generated.png")));
                        } catch (Exception ignored) {}
                    }
                    System.exit(0);
                }, "selftest").start();
            } else if (shotDir != null) {
                new Thread(() -> {
                    try { Thread.sleep(1200); } catch (InterruptedException ignored) {}
                    shoot(win, new File(shotDir));
                    System.exit(0);
                }, "shot").start();
            }
        });
    }

    private static String arg(String[] args, String key) {
        for (int i = 0; i < args.length - 1; i++) if (args[i].equals(key)) return args[i + 1];
        return null;
    }

    private static void shoot(MainWindow win, File dir) {
        dir.mkdirs();
        String[] names = {"home", "generate", "gallery", "history", "settings"};
        for (int i = 0; i < names.length; i++) {
            final int idx = i;
            try {
                SwingUtilities.invokeAndWait(() -> {
                    if (idx == 1 && win.generateScreen.currentModel() == null) {
                        java.util.List<com.nigtm.desktop.core.Catalog.Model> ready = com.nigtm.desktop.core.Catalog.readyModels();
                        if (!ready.isEmpty()) win.openGenerate(ready.get(0));
                    }
                    win.switchTo(idx);
                    win.validate();
                    win.repaint();
                });
                Thread.sleep(700);
                SwingUtilities.invokeAndWait(() -> capture((JComponent) win.getContentPane(), new File(dir, names[idx] + ".png")));
            } catch (Exception ignored) {}
        }
    }

    private static void capture(JComponent c, File out) {
        BufferedImage img = new BufferedImage(c.getWidth(), c.getHeight(), BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        c.printAll(g);
        g.dispose();
        try { ImageIO.write(img, "png", out); } catch (Exception ignored) {}
    }
}

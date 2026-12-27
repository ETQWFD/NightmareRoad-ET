package com.nigtm.desktop.ui;

import com.nigtm.desktop.core.AppEnv;
import com.nigtm.desktop.core.Prefs;
import com.nigtm.desktop.core.RemoteExtras;

import javax.swing.*;
import java.awt.*;
import java.io.IOException;
import java.net.URI;
import java.nio.file.*;
import java.util.List;
import java.util.stream.Stream;

/** 设置页：目录、线程、社区保护、公告/更新与引擎信息。 */
public class SettingsScreen implements Page {
    public static final int DESKTOP_VERSION_CODE = 12;
    private final JPanel root = new JPanel(new BorderLayout());
    private final JPanel body = UI.vbox();
    private final JLabel threadsVal = UI.label("", Theme.bold(12.5f), Theme.TEXT);
    private final Widgets.MSlider threads = new Widgets.MSlider(1, Math.max(2, Runtime.getRuntime().availableProcessors()), 4);

    public SettingsScreen(MainWindow win) {
        root.setOpaque(false);
        body.setOpaque(false);
        body.setBorder(BorderFactory.createEmptyBorder(14, 18, 18, 18));

        JPanel head = UI.vbox();
        head.add(UI.title("设置"));
        head.add(Box.createVerticalStrut(3));
        head.add(UI.sub("桌面版 " + AppEnv.version + " · 手机版同款体验"));
        head.setMaximumSize(new Dimension(Integer.MAX_VALUE, 64));
        body.add(head);
        body.add(Box.createVerticalStrut(14));

        body.add(sectionTitle("存储"));
        body.add(card(
                row("模型目录", AppEnv.modelsDir.toString(), "打开", () -> AppEnv.open(AppEnv.modelsDir)),
                divider(),
                row("LoRA 目录", AppEnv.lorasDir.toString(), "打开", () -> AppEnv.open(AppEnv.lorasDir)),
                divider(),
                row("输出目录", AppEnv.outputsDir.toString(), "打开", () -> AppEnv.open(AppEnv.outputsDir)),
                divider(),
                row("临时文件", "实时预览缓存，可随时清理", "清理", () -> {
                    int n = clearDir(AppEnv.tmpDir);
                    UI.toast(root, "已清理 " + n + " 个临时文件");
                }),
                divider(),
                row("缩略图缓存", "图片社区本地缓存，可重新加载", "清理", () -> {
                    int n = clearTree(AppEnv.cacheDir.resolve("thumbs"));
                    UI.toast(root, "已清理 " + n + " 个缩略图缓存");
                })
        ));
        body.add(Box.createVerticalStrut(16));

        body.add(sectionTitle("引擎"));
        boolean ok = AppEnv.engineExists();
        body.add(card(
                row("sd-cli 引擎", ok ? "已内置完整推理引擎（engine/sd-cli.exe）" : AppEnv.engineSearchReport(), ok ? "正常" : "缺失", null),
                divider(),
                row("完整后端", "stable-diffusion.cpp 完整 CPU 版 · 文生图 / 图生图 / LoRA / 实时预览", ok ? "已内置" : "缺失", null),
                divider(),
                row("参数对接", "sd-cli --init-img --strength --lora-model-dir <lora:name:weight>", "真实调用", null),
                divider(),
                threadRow()
        ));
        body.add(Box.createVerticalStrut(16));

        body.add(sectionTitle("图片社区"));
        body.add(card(
                rowCtrl("社区内容保护", "缩略图默认模糊，点击确认后再看原图",
                        new Widgets.MToggle(Prefs.getBool("gallery_blur", true)) {{
                            setOnChange(v -> {
                                Prefs.put("gallery_blur", v);
                                UI.toast(root, v ? "已开启社区内容保护" : "已关闭社区内容保护");
                            });
                        }})
        ));
        body.add(Box.createVerticalStrut(16));

        body.add(sectionTitle("公告与更新"));
        body.add(card(
                row("检查桌面版更新", "从官方仓库读取 desktop-update.json", "检查", this::checkUpdate),
                divider(),
                row("最新公告", "与手机版同源的官方公告中心", "查看", this::showAnnouncement),
                divider(),
                row("项目官网", "etc.tw.kg · GitHub ETQWFD/NightmareRoad-ET", "打开", () -> openUrl("https://etc.tw.kg"))
        ));
        body.add(Box.createVerticalStrut(16));

        body.add(sectionTitle("关于"));
        body.add(card(
                row("NIGTM 桌面版", AppEnv.version + " · Java + 原生 C++ 引擎", "", null),
                divider(),
                row("手机版基线", "4.0.8-et.284（versionCode 358）", "", null),
                divider(),
                row("开源仓库", "github.com/ETQWFD/NightmareRoad-ET", "查看", () -> openUrl("https://github.com/ETQWFD/NightmareRoad-ET")),
                divider(),
                row("界面", "手机同款五页 + 手机比例窗口，可拖拽缩放", "", null)
        ));
        body.add(Box.createVerticalStrut(18));

        JComponent reset = new Widgets.MButton("重置线程配置", Widgets.MButton.Kind.OUTLINE);
        reset.setMaximumSize(new Dimension(Integer.MAX_VALUE, 42));
        reset.setPreferredSize(new Dimension(10, 42));
        ((JButton) reset).addActionListener(e -> {
            Prefs.put("threads", Runtime.getRuntime().availableProcessors());
            threads.setValue(Math.min(threads.getValue() + 1, Runtime.getRuntime().availableProcessors()));
            threadsVal.setText(String.valueOf(threads.getValue()));
            UI.toast(root, "已恢复默认线程数");
        });
        body.add(reset);
        body.add(Box.createVerticalStrut(12));
        JLabel foot = UI.label("NIGTM · 在电脑上还原手机版的一整套创作体验", Theme.regular(10.5f), new Color(0x5C6088));
        foot.setAlignmentX(Component.LEFT_ALIGNMENT);
        body.add(foot);

        int cores = Math.max(2, Runtime.getRuntime().availableProcessors());
        int def = Math.max(1, Integer.parseInt(Prefs.get("threads", String.valueOf(cores))));
        threads.setValue(Math.min(def, cores));
        threads.setOnChange(v -> {
            threadsVal.setText(String.valueOf(v));
            Prefs.put("threads", v);
        });
        threadsVal.setText(String.valueOf(threads.getValue()));

        JPanel wrap = new JPanel(new BorderLayout());
        wrap.setOpaque(false);
        wrap.add(body, BorderLayout.NORTH);
        root.add(UI.scroll(wrap), BorderLayout.CENTER);
    }

    private void checkUpdate() {
        UI.toast(root, "正在检查更新…");
        new Thread(() -> {
            try {
                RemoteExtras.UpdateInfo u = RemoteExtras.checkUpdate();
                SwingUtilities.invokeLater(() -> {
                    boolean newer = u.versionCode > DESKTOP_VERSION_CODE;
                    String msg = (newer ? "发现新版本 " : "当前已是最新/线上版本 ")
                            + (u.version.isBlank() ? "" : u.version) + "（code " + u.versionCode + "）\n\n"
                            + (u.notes == null ? "" : u.notes) + "\n\n下载地址：\n" + u.url;
                    Object[] opts = newer ? new Object[]{"打开下载页", "复制地址", "关闭"} : new Object[]{"关闭"};
                    int r = JOptionPane.showOptionDialog(root, msg, "桌面版更新", JOptionPane.DEFAULT_OPTION,
                            JOptionPane.INFORMATION_MESSAGE, null, opts, opts[0]);
                    if (newer && r == 0) openUrl(u.url);
                    if (newer && r == 1) {
                        Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new java.awt.datatransfer.StringSelection(u.url), null);
                        UI.toast(root, "下载地址已复制");
                    }
                });
            } catch (Exception ex) {
                SwingUtilities.invokeLater(() -> UI.toast(root, "检查更新失败：" + ex.getMessage()));
            }
        }, "desktop-update").start();
    }

    private void showAnnouncement() {
        UI.toast(root, "正在加载最新公告…");
        new Thread(() -> {
            try {
                RemoteExtras.Announcement a = RemoteExtras.latestAnnouncement();
                SwingUtilities.invokeLater(() -> HomeScreen.showLongMessage(a.title, a.content));
            } catch (Exception ex) {
                SwingUtilities.invokeLater(() -> UI.toast(root, "公告加载失败：" + ex.getMessage()));
            }
        }, "settings-announce").start();
    }

    private void openUrl(String url) {
        try {
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE))
                Desktop.getDesktop().browse(URI.create(url));
            else UI.toast(root, "请在浏览器打开：" + url);
        } catch (Exception e) { UI.toast(root, "请在浏览器打开：" + url); }
    }

    private JComponent sectionTitle(String t) {
        JPanel p = new JPanel(new BorderLayout());
        p.setOpaque(false);
        p.setMaximumSize(new Dimension(Integer.MAX_VALUE, 24));
        p.add(UI.label(t, Theme.bold(12f), Theme.MUTED), BorderLayout.WEST);
        p.setBorder(BorderFactory.createEmptyBorder(0, 4, 8, 0));
        return p;
    }

    private Widgets.RoundPanel card(JComponent... rows) {
        Widgets.RoundPanel p = new Widgets.RoundPanel(null);
        p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));
        p.setBorder(BorderFactory.createEmptyBorder(4, 14, 4, 14));
        p.setMaximumSize(new Dimension(Integer.MAX_VALUE, 1000));
        for (JComponent r : rows) p.add(r);
        return p;
    }

    private JComponent divider() {
        JPanel p = new JPanel() {
            @Override protected void paintComponent(Graphics g) {
                g.setColor(new Color(0x272B48));
                g.fillRect(0, 0, getWidth(), 1);
            }
        };
        p.setOpaque(false);
        p.setMaximumSize(new Dimension(Integer.MAX_VALUE, 1));
        p.setPreferredSize(new Dimension(10, 1));
        return p;
    }

    private JComponent rowCtrl(String title, String sub, JComponent ctrl) {
        JPanel p = new JPanel(new BorderLayout(10, 0));
        p.setOpaque(false);
        p.setBorder(BorderFactory.createEmptyBorder(11, 0, 11, 0));
        JPanel left = UI.vbox();
        left.add(UI.label(title, Theme.medium(12.5f), Theme.TEXT));
        if (sub != null && !sub.isEmpty()) {
            left.add(Box.createVerticalStrut(2));
            JLabel s = UI.label(sub, Theme.regular(10f), Theme.MUTED);
            s.setPreferredSize(new Dimension(230, 15));
            s.setMinimumSize(new Dimension(40, 15));
            s.setMaximumSize(new Dimension(230, 15));
            left.add(s);
        }
        p.add(left, BorderLayout.CENTER);
        p.add(ctrl, BorderLayout.EAST);
        p.setMaximumSize(new Dimension(Integer.MAX_VALUE, 64));
        return p;
    }

    private JComponent row(String title, String sub, String action, Runnable onClick) {
        JPanel p = new JPanel(new BorderLayout(10, 0));
        p.setOpaque(false);
        p.setBorder(BorderFactory.createEmptyBorder(11, 0, 11, 0));
        JPanel left = UI.vbox();
        left.add(UI.label(title, Theme.medium(12.5f), Theme.TEXT));
        if (sub != null && !sub.isEmpty()) {
            JLabel s = UI.label(sub, Theme.regular(10f), Theme.MUTED);
            s.setToolTipText(sub);
            s.setPreferredSize(new Dimension(225, 15));
            s.setMinimumSize(new Dimension(40, 15));
            s.setMaximumSize(new Dimension(225, 15));
            left.add(Box.createVerticalStrut(2));
            left.add(s);
        }
        p.add(left, BorderLayout.CENTER);
        if (action != null && !action.isEmpty()) {
            if (onClick == null) {
                p.add(UI.label(action, Theme.medium(10.5f), action.contains("缺失") ? Theme.RED : Theme.GREEN), BorderLayout.EAST);
            } else {
                JComponent b = new Widgets.MButton(action, Widgets.MButton.Kind.TONAL);
                b.setFont(Theme.bold(11f));
                ((JButton) b).addActionListener(e -> onClick.run());
                p.add(b, BorderLayout.EAST);
            }
        }
        p.setMaximumSize(new Dimension(Integer.MAX_VALUE, 74));
        return p;
    }

    private JComponent threadRow() {
        JPanel p = new JPanel(new BorderLayout(8, 0));
        p.setOpaque(false);
        p.setBorder(BorderFactory.createEmptyBorder(9, 0, 9, 0));
        JPanel left = UI.vbox();
        left.add(UI.label("CPU 线程数", Theme.medium(12.5f), Theme.TEXT));
        JLabel hint = UI.label("核数越多越快，但更吃性能", Theme.regular(10.5f), Theme.MUTED);
        left.add(Box.createVerticalStrut(2));
        left.add(hint);
        p.add(left, BorderLayout.WEST);
        JPanel right = new JPanel(new BorderLayout(6, 0));
        right.setOpaque(false);
        right.add(threads, BorderLayout.CENTER);
        threadsVal.setPreferredSize(new Dimension(22, 18));
        right.add(threadsVal, BorderLayout.EAST);
        right.setPreferredSize(new Dimension(150, 34));
        p.add(right, BorderLayout.EAST);
        p.setMaximumSize(new Dimension(Integer.MAX_VALUE, 62));
        return p;
    }

    private int clearDir(Path dir) {
        int n = 0;
        if (!Files.isDirectory(dir)) return 0;
        try (Stream<Path> s = Files.list(dir)) {
            for (Path p : s.toList()) {
                try { Files.deleteIfExists(p); n++; } catch (IOException ignored) {}
            }
        } catch (IOException ignored) {}
        return n;
    }

    private int clearTree(Path dir) {
        if (!Files.isDirectory(dir)) return 0;
        final int[] n = {0};
        try (Stream<Path> s = Files.walk(dir)) {
            List<Path> list = s.sorted(java.util.Comparator.reverseOrder()).toList();
            for (Path p : list) {
                if (p.equals(dir)) continue;
                try { Files.deleteIfExists(p); n[0]++; } catch (IOException ignored) {}
            }
        } catch (IOException ignored) {}
        return n[0];
    }

    @Override public JComponent root() { return root; }
}
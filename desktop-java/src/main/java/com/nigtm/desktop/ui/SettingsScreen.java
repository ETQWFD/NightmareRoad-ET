package com.nigtm.desktop.ui;

import com.nigtm.desktop.core.AppEnv;
import com.nigtm.desktop.core.Catalog;
import com.nigtm.desktop.core.Prefs;

import javax.swing.*;
import java.awt.*;
import java.awt.event.*;
import java.io.IOException;
import java.nio.file.*;
import java.util.stream.Stream;

/** 设置页：目录、线程、关于与缓存清理。 */
public class SettingsScreen implements Page {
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
                row("输出目录", AppEnv.outputsDir.toString(), "打开", () -> AppEnv.open(AppEnv.outputsDir)),
                divider(),
                row("临时文件", "实时预览缓存，可随时清理", "清理", () -> {
                    int n = clearDir(AppEnv.tmpDir);
                    UI.toast(root, "已清理 " + n + " 个临时文件");
                })
        ));
        body.add(Box.createVerticalStrut(16));

        body.add(sectionTitle("引擎"));
        boolean ok = AppEnv.engineExists();
        body.add(card(
                row("sd-cli 引擎", ok ? AppEnv.sdCli().toString() : AppEnv.engineSearchReport(), ok ? "正常" : "缺失", null),
                divider(),
                threadRow()
        ));
        body.add(Box.createVerticalStrut(16));

        body.add(sectionTitle("图片社区"));
        body.add(card(
                row("缩略图缓存", "第二次打开社区直接命中本地缓存", "清理", () -> {
                    int n = clearDir(AppEnv.dataDir.resolve("cache/thumbs"));
                    UI.toast(root, "已清理 " + n + " 张缩略图");
                }),
                divider(),
                row("索引策略", "一次 index.json 取全量，镜像自动切换，不再逐张请求", "已优化", null),
                divider(),
                toggleRow()
        ));
        body.add(Box.createVerticalStrut(16));

        body.add(sectionTitle("关于"));
        body.add(card(
                row("NIGTM 桌面版", AppEnv.version + " · Java + 原生 C++ 引擎", "", null),
                divider(),
                row("手机版基线", "4.0.0-et.265（versionCode 340）", "", null),
                divider(),
                row("开源仓库", "github.com/ETQWFD/NightmareRoad-ET", "", null),
                divider(),
                row("界面", "430 × 900 手机比例，可拖拽缩放", "", null)
        ));
        body.add(Box.createVerticalStrut(18));

        JComponent reset = new Widgets.MButton("重置本地配置", Widgets.MButton.Kind.OUTLINE);
        reset.setMaximumSize(new Dimension(Integer.MAX_VALUE, 42));
        reset.setPreferredSize(new Dimension(10, 42));
        ((JButton) reset).addActionListener(e -> {
            Prefs.put("threads", Runtime.getRuntime().availableProcessors());
            threads.setValue(Runtime.getRuntime().availableProcessors());
            threadsVal.setText(String.valueOf(Runtime.getRuntime().availableProcessors()));
            UI.toast(root, "已恢复默认线程数");
        });
        body.add(reset);
        body.add(Box.createVerticalStrut(12));
        JLabel foot = UI.label("NIGTM · 在电脑上还原手机版的一整套创作体验", Theme.regular(10.5f), new Color(0x5C6088));
        foot.setAlignmentX(Component.LEFT_ALIGNMENT);
        body.add(foot);

        int def = Math.max(1, Integer.parseInt(Prefs.get("threads", String.valueOf(Runtime.getRuntime().availableProcessors()))));
        threads.setValue(Math.min(def, Math.max(2, Runtime.getRuntime().availableProcessors())));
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

    private JComponent row(String title, String sub, String action, Runnable onClick) {
        JPanel p = new JPanel(new BorderLayout(10, 0));
        p.setOpaque(false);
        p.setBorder(BorderFactory.createEmptyBorder(11, 0, 11, 0));
        JPanel left = UI.vbox();
        left.add(UI.label(title, Theme.medium(12.5f), Theme.TEXT));
        if (sub != null && !sub.isEmpty()) {
            JLabel s = UI.label(sub, Theme.regular(10.5f), Theme.MUTED);
            s.setToolTipText(sub);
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
        p.setMaximumSize(new Dimension(Integer.MAX_VALUE, 64));
        return p;
    }

    private JComponent toggleRow() {
        JPanel p = new JPanel(new BorderLayout(10, 0));
        p.setOpaque(false);
        p.setBorder(BorderFactory.createEmptyBorder(10, 0, 10, 0));
        JPanel left = UI.vbox();
        left.add(UI.label("社区内容保护", Theme.medium(12.5f), Theme.TEXT));
        left.add(Box.createVerticalStrut(2));
        left.add(UI.label("缩略图默认模糊，点击确认后查看原图", Theme.regular(10.5f), Theme.MUTED));
        p.add(left, BorderLayout.CENTER);
        Widgets.MToggle t = new Widgets.MToggle(Prefs.getBool("gallery_blur", true));
        t.setOnChange(v -> Prefs.put("gallery_blur", v));
        p.add(t, BorderLayout.EAST);
        p.setMaximumSize(new Dimension(Integer.MAX_VALUE, 64));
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

    @Override public JComponent root() { return root; }
}

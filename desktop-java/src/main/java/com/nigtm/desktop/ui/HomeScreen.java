package com.nigtm.desktop.ui;

import com.nigtm.desktop.core.AppEnv;
import com.nigtm.desktop.core.Catalog;
import com.nigtm.desktop.core.Downloader;

import javax.swing.*;
import java.awt.*;
import java.awt.event.*;
import java.awt.geom.RoundRectangle2D;
import java.util.*;
import java.util.List;

/** 模型页：CPU / NPU 分栏、搜索、下载与“使用”。 */
public class HomeScreen implements Page {
    private final MainWindow win;
    private final JPanel root = new JPanel(new BorderLayout());
    private final JPanel list = UI.vbox();
    private final List<ModelCard> cards = new ArrayList<>();
    private final JTextField search = new Widgets.HintField("搜索模型（中文 / 英文 / 型号）…");
    private final JLabel countLabel;
    private int tab = 0;
    private JComponent tabCpu, tabNpu;

    public HomeScreen(MainWindow win) {
        this.win = win;
        root.setOpaque(false);
        root.setBorder(BorderFactory.createEmptyBorder(14, 18, 0, 16));

        JPanel head = UI.vbox();
        head.setOpaque(false);
        JPanel titleRow = new JPanel(new BorderLayout());
        titleRow.setOpaque(false);
        titleRow.add(UI.title("模型"), BorderLayout.WEST);
        countLabel = UI.label("", Theme.medium(11f), Theme.MUTED);
        titleRow.add(countLabel, BorderLayout.EAST);
        head.add(titleRow);
        head.add(Box.createVerticalStrut(3));
        head.add(UI.sub("CPU 本地推理 · 37 个模型可直接运行"));
        head.add(Box.createVerticalStrut(14));

        // 搜索框
        JPanel searchBox = new JPanel(new BorderLayout(8, 0)) {
            @Override protected void paintComponent(Graphics g) {
                Graphics2D g2 = Theme.g2(g);
                Theme.fillRound(g2, 0, 0, getWidth() - 1, getHeight() - 1, 14, Theme.CARD);
                Theme.drawRound(g2, 0, 0, getWidth() - 1, getHeight() - 1, 14, Theme.OUTLINE, 1f);
                g2.dispose();
            }
        };
        searchBox.setOpaque(false);
        searchBox.setBorder(BorderFactory.createEmptyBorder(0, 12, 0, 12));
        JComponent searchIcon = new JComponent() {
            @Override protected void paintComponent(Graphics g) {
                Graphics2D g2 = Theme.g2(g);
                Icons.paint(g2, Icons.SEARCH, 0, (getHeight() - 16) / 2, 16, Theme.MUTED, 1.8f);
                g2.dispose();
            }
        };
        searchIcon.setPreferredSize(new Dimension(16, 16));
        searchBox.add(searchIcon, BorderLayout.WEST);
        search.setToolTipText("搜索模型");
        javax.swing.Timer debounce = new javax.swing.Timer(160, e -> refresh());
        debounce.setRepeats(false);
        search.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
            public void insertUpdate(javax.swing.event.DocumentEvent e) { debounce.restart(); }
            public void removeUpdate(javax.swing.event.DocumentEvent e) { debounce.restart(); }
            public void changedUpdate(javax.swing.event.DocumentEvent e) { debounce.restart(); }
        });
        searchBox.add(search, BorderLayout.CENTER);
        head.add(searchBox);
        head.add(Box.createVerticalStrut(12));

        // 分栏
        JPanel tabs = UI.hbox();
        tabCpu = tabButton("CPU 模型", 0);
        tabNpu = tabButton("NPU 模型", 1);
        tabs.add(tabCpu);
        tabs.add(Box.createHorizontalStrut(8));
        tabs.add(tabNpu);
        tabs.add(Box.createHorizontalGlue());
        head.add(tabs);
        head.add(Box.createVerticalStrut(12));
        root.add(head, BorderLayout.NORTH);

        JPanel listWrap = new JPanel(new BorderLayout());
        listWrap.setOpaque(false);
        listWrap.setBorder(BorderFactory.createEmptyBorder(0, 0, 12, 0));
        list.setOpaque(false);
        listWrap.add(list, BorderLayout.NORTH);
        root.add(UI.scroll(listWrap), BorderLayout.CENTER);

        refresh();
    }

    private JComponent tabButton(String text, int idx) {
        JComponent c = new JComponent() {
            boolean hover;
            {
                setPreferredSize(new Dimension(104, 34));
                setMaximumSize(new Dimension(104, 34));
                setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
                addMouseListener(new MouseAdapter() {
                    public void mouseEntered(MouseEvent e) { hover = true; repaint(); }
                    public void mouseExited(MouseEvent e) { hover = false; repaint(); }
                    public void mouseClicked(MouseEvent e) { tab = idx; refresh(); tabCpu.repaint(); tabNpu.repaint(); }
                });
            }
            @Override protected void paintComponent(Graphics g) {
                Graphics2D g2 = Theme.g2(g);
                boolean sel = tab == idx;
                Color bg = sel ? Theme.PRIMARY : (hover ? Theme.CARD_HI : Theme.CARD);
                Theme.fillRound(g2, 0, 0, getWidth(), getHeight(), 17, bg);
                if (!sel) Theme.drawRound(g2, 0, 0, getWidth() - 1, getHeight() - 1, 17, Theme.OUTLINE, 1f);
                g2.setFont(Theme.bold(12.5f));
                g2.setColor(sel ? Theme.ON_PRIMARY : Theme.MUTED);
                FontMetrics fm = g2.getFontMetrics();
                g2.drawString(text, (getWidth() - fm.stringWidth(text)) / 2, (getHeight() - fm.getHeight()) / 2 + fm.getAscent());
                g2.dispose();
            }
        };
        return c;
    }

    public void refresh() {
        String q = search.getText().trim().toLowerCase(Locale.ROOT);
        list.removeAll();
        cards.clear();
        int ready = 0;
        int shown = 0;
        for (Catalog.Model m : Catalog.models) {
            if ((tab == 0) != !m.npu) continue;
            if (m.ready()) ready++;
            if (!q.isEmpty() && !(m.name + " " + m.id + " " + m.desc).toLowerCase(Locale.ROOT).contains(q)) continue;
            ModelCard c = new ModelCard(m);
            cards.add(c);
            list.add(c);
            list.add(Box.createVerticalStrut(9));
            shown++;
        }
        if (shown == 0) {
            JPanel empty = UI.vbox();
            empty.setBorder(BorderFactory.createEmptyBorder(40, 10, 10, 10));
            JLabel e = UI.label("没有匹配的模型", Theme.medium(13f), Theme.MUTED);
            e.setAlignmentX(Component.LEFT_ALIGNMENT);
            empty.add(e);
            list.add(empty);
        }
        countLabel.setText("就绪 " + ready + " · 共 " + shown);
        list.revalidate();
        list.repaint();
    }

    @Override public JComponent root() { return root; }

    @Override public void onShow() {
        refresh();
    }

    /** 单个模型卡片。 */
    class ModelCard extends JPanel {
        final Catalog.Model m;
        double progress = -1;
        JComponent action;
        JLabel actionLabel;
        JLabel sizeLabel;
        String speedText = "";
        long downloaded, totalBytes;

        ModelCard(Catalog.Model m) {
            this.m = m;
            setOpaque(false);
            setLayout(new BorderLayout(12, 0));
            setBorder(BorderFactory.createEmptyBorder(12, 12, 12, 12));
            setMaximumSize(new Dimension(Integer.MAX_VALUE, 92));
            setPreferredSize(new Dimension(10, 92));
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));

            // 旧版只给卡片背景绑了鼠标事件；Swing 的点击会落到 JLabel 子组件，
            // 点模型名/说明/大小完全没反应，看起来就是“下载/使用按钮点不动”。
            // 这里把同一套点击逻辑递归绑到卡片所有非按钮子组件。
            MouseAdapter cardClick = new MouseAdapter() {
                public void mouseClicked(MouseEvent e) {
                    if (m.npu) { UI.toast(HomeScreen.this.root, "电脑版为 CPU 引擎，暂不支持 NPU 模型"); return; }
                    if (!m.ready()) {
                        if (progress >= 0) { Downloader.cancel(); UI.toast(HomeScreen.this.root, "已暂停，下次下载会续传"); }
                        else startDownload();
                        return;
                    }
                    win.openGenerate(m);
                }
            };
            addMouseListener(cardClick);

            JComponent thumb = new JComponent() {
                @Override protected void paintComponent(Graphics g) {
                    Graphics2D g2 = Theme.g2(g);
                    GradientPaint gp = new GradientPaint(0, 0, grad(m.id, 0), getWidth(), getHeight(), grad(m.id, 1));
                    g2.setPaint(gp);
                    g2.fillRoundRect(0, 0, getWidth(), getHeight(), 14, 14);
                    String ini = initials(m.name);
                    g2.setFont(Theme.bold(17f));
                    g2.setColor(new Color(255, 255, 255, 220));
                    FontMetrics fm = g2.getFontMetrics();
                    g2.drawString(ini, (getWidth() - fm.stringWidth(ini)) / 2, (getHeight() - fm.getHeight()) / 2 + fm.getAscent());
                    g2.dispose();
                }
            };
            thumb.setPreferredSize(new Dimension(58, 58));
            thumb.setMaximumSize(new Dimension(58, 58));
            add(thumb, BorderLayout.WEST);

            JPanel body = new JPanel();
            body.setOpaque(false);
            body.setLayout(new BoxLayout(body, BoxLayout.Y_AXIS));
            JPanel nameRow = UI.hbox();
            nameRow.setOpaque(false);
            JLabel name = UI.label(m.name, Theme.bold(14f), Theme.TEXT);
            nameRow.add(name);
            nameRow.add(Box.createHorizontalStrut(7));
            nameRow.add(chip(m.npu ? "NPU" : "CPU", m.npu ? new Color(0x4A3B23) : new Color(0x243B33),
                    m.npu ? new Color(0xFFC46B) : Theme.GREEN));
            nameRow.add(Box.createHorizontalGlue());
            body.add(nameRow);
            body.add(Box.createVerticalStrut(3));
            JLabel desc = UI.label(m.desc.isEmpty() ? m.id : m.desc, Theme.regular(11.5f), Theme.MUTED);
            body.add(desc);
            body.add(Box.createVerticalStrut(5));
            JLabel size = UI.label((m.sizeText.isEmpty() ? "" : m.sizeText + " · ") + (m.ready() ? "已就绪" : "未下载"),
                    Theme.medium(10.5f), m.ready() ? Theme.GREEN : Theme.MUTED);
            sizeLabel = size;
            body.add(size);
            add(body, BorderLayout.CENTER);

            JPanel right = new JPanel();
            right.setOpaque(false);
            right.setLayout(new BoxLayout(right, BoxLayout.Y_AXIS));
            actionLabel = UI.label(m.npu ? "不支持" : (m.ready() ? "使用" : "下载"), Theme.bold(12f),
                    m.npu ? Theme.MUTED : (m.ready() ? Theme.ON_PRIMARY : Theme.TEXT));
            action = new JComponent() {
                boolean hover;
                {
                    setPreferredSize(new Dimension(62, 32));
                    setMaximumSize(new Dimension(62, 32));
                    setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
                    addMouseListener(new MouseAdapter() {
                        public void mouseEntered(MouseEvent e) { hover = true; repaint(); }
                        public void mouseExited(MouseEvent e) { hover = false; repaint(); }
                        public void mouseClicked(MouseEvent e) {
                            e.consume();
                            if (m.npu) { UI.toast(root, "电脑版为 CPU 引擎，暂不支持 NPU 模型"); return; }
                            if (m.ready()) win.openGenerate(m);
                            else startDownload();
                        }
                    });
                }
                @Override protected void paintComponent(Graphics g) {
                    Graphics2D g2 = Theme.g2(g);
                    boolean ready = m.ready();
                    Color bg = m.npu ? Theme.CARD : ready ? Theme.PRIMARY : (hover ? new Color(0x32375C) : new Color(0x272C4C));
                    Theme.fillRound(g2, 0, 0, getWidth(), getHeight(), 16, bg);
                    if (!ready) Theme.drawRound(g2, 0, 0, getWidth() - 1, getHeight() - 1, 16, new Color(0x3A4066), 1f);
                    g2.setFont(Theme.bold(12f));
                    g2.setColor(m.npu ? Theme.MUTED : ready ? Theme.ON_PRIMARY : Theme.GOLD);
                    String t = progress >= 0 ? (int) (progress * 100) + "%" : actionLabel.getText();
                    FontMetrics fm = g2.getFontMetrics();
                    g2.drawString(t, (getWidth() - fm.stringWidth(t)) / 2, (getHeight() - fm.getHeight()) / 2 + fm.getAscent());
                    g2.dispose();
                }
            };
            right.add(Box.createVerticalGlue());
            right.add(action);
            right.add(Box.createVerticalGlue());
            add(right, BorderLayout.EAST);

            bindClick(cardClick, thumb, body, nameRow, name, desc, size);
        }

        private void bindClick(MouseAdapter adapter, Component... comps) {
            for (Component c : comps) {
                if (c instanceof JComponent jc) {
                    jc.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
                    jc.addMouseListener(adapter);
                }
            }
        }

        void startDownload() {
            if (progress >= 0) return;
            progress = 0;
            action.repaint();
            new Thread(() -> {
                try {
                    Downloader.download(m, (done, total, speed) -> SwingUtilities.invokeLater(() -> {
                        progress = total > 0 ? Math.min(0.99, done / (double) total) : 0.5;
                        downloaded = done;
                        totalBytes = total;
                        speedText = speed == null ? "" : speed;
                        if (sizeLabel != null) {
                            String pct = total > 0
                                    ? String.format(Locale.ROOT, "%.0f%%", done * 100.0 / total)
                                    : String.format(Locale.ROOT, "%.1f MB", done / 1048576.0);
                            sizeLabel.setText("下载中 " + pct
                                    + (speedText.isEmpty() ? "" : " · " + speedText)
                                    + (total > 0 ? " · " + String.format(Locale.ROOT, "%.1f/%.1f GB",
                                    done / 1073741824.0, total / 1073741824.0) : ""));
                        }
                        repaint();
                        action.repaint();
                    }));
                    SwingUtilities.invokeLater(() -> {
                        progress = -1;
                        UI.toast(root, m.name + " 下载完成");
                        refresh();
                    });
                } catch (Exception ex) {
                    SwingUtilities.invokeLater(() -> {
                        progress = -1;
                        if (sizeLabel != null) sizeLabel.setText((m.sizeText.isEmpty() ? "" : m.sizeText + " · ") + "未下载 · 点击重试");
                        UI.toast(root, "下载失败：" + (ex.getMessage() == null ? "网络错误" : ex.getMessage()));
                        refresh();
                    });
                }
            }, "model-dl").start();
        }

        @Override protected void paintComponent(Graphics g) {
            Graphics2D g2 = Theme.g2(g);
            boolean sel = win.currentModel == m;
            Theme.fillRound(g2, 0, 0, getWidth() - 1, getHeight() - 1, Theme.RADIUS, Theme.CARD);
            if (sel) Theme.drawRound(g2, 0, 0, getWidth() - 1, getHeight() - 1, Theme.RADIUS, Theme.PRIMARY, 1.4f);
            if (progress >= 0) {
                Shape clip = new RoundRectangle2D.Double(0, 0, getWidth() - 1, getHeight() - 1, Theme.RADIUS, Theme.RADIUS);
                Shape old = g2.getClip();
                g2.clip(clip);
                g2.setColor(new Color(0x33385C));
                g2.fillRect(0, getHeight() - 4, getWidth(), 4);
                g2.setColor(Theme.PRIMARY);
                g2.fillRect(0, getHeight() - 4, (int) (getWidth() * progress), 4);
                g2.setClip(old);
            }
            g2.dispose();
            super.paintComponent(g);
        }
    }

    static Color grad(String id, int idx) {
        int h = Math.abs(id.hashCode());
        float hue = (h % 360) / 360f;
        Color a = Color.getHSBColor(hue, 0.45f, 0.55f);
        Color b = Color.getHSBColor((hue + 0.08f) % 1f, 0.55f, 0.32f);
        return idx == 0 ? a : b;
    }

    static String initials(String name) {
        String s = name.replaceAll("[^A-Za-z0-9\\u4e00-\\u9fa5]", "");
        if (s.isEmpty()) return "AI";
        if (s.length() <= 2) return s.toUpperCase(Locale.ROOT);
        return s.substring(0, 2).toUpperCase(Locale.ROOT);
    }

    static JComponent chip(String text, Color bg, Color fg) {
        return new JComponent() {
            {
                setPreferredSize(new Dimension(34, 17));
                setMaximumSize(new Dimension(34, 17));
            }
            @Override protected void paintComponent(Graphics g) {
                Graphics2D g2 = Theme.g2(g);
                Theme.fillRound(g2, 0, 0, getWidth(), getHeight(), 8, bg);
                g2.setFont(Theme.bold(9f));
                g2.setColor(fg);
                FontMetrics fm = g2.getFontMetrics();
                g2.drawString(text, (getWidth() - fm.stringWidth(text)) / 2, (getHeight() - fm.getHeight()) / 2 + fm.getAscent());
                g2.dispose();
            }
        };
    }
}

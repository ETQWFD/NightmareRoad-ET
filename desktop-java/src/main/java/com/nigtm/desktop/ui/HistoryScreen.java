package com.nigtm.desktop.ui;

import com.nigtm.desktop.core.AppEnv;
import com.nigtm.desktop.core.HistoryStore;

import javax.imageio.ImageIO;
import javax.swing.*;
import java.awt.*;
import java.awt.event.*;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** 本地历史：查看输出图、复用参数、删除记录与文件。 */
public class HistoryScreen implements Page {
    private static final int PAGE = 20;
    private final MainWindow win;
    private final JPanel root = new JPanel(new BorderLayout());
    private final JPanel grid = new JPanel(new GridLayout(0, 2, 9, 9));
    private final JLabel status = UI.label("", Theme.regular(11f), Theme.MUTED);
    private final JPanel footer = UI.vbox();
    private final ExecutorService pool = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "history-thumb"); t.setDaemon(true); return t;
    });
    private final Map<String, BufferedImage> images = new HashMap<>();
    private int shown = PAGE;
    private JComponent loadMore;

    public HistoryScreen(MainWindow win) {
        this.win = win;
        root.setOpaque(false);
        root.setBorder(BorderFactory.createEmptyBorder(14, 18, 0, 14));

        JPanel head = new JPanel(new BorderLayout());
        head.setOpaque(false);
        JPanel left = UI.vbox();
        left.add(UI.title("历史"));
        left.add(Box.createVerticalStrut(3));
        left.add(UI.sub("本地生成记录 · 点击图片查看原图"));
        head.add(left, BorderLayout.WEST);
        Widgets.MButton folder = new Widgets.MButton("输出目录", Widgets.MButton.Kind.TONAL);
        folder.setFont(Theme.bold(11f));
        folder.addActionListener(e -> AppEnv.open(AppEnv.outputsDir));
        head.add(folder, BorderLayout.EAST);
        head.setMaximumSize(new Dimension(Integer.MAX_VALUE, 64));
        root.add(head, BorderLayout.NORTH);

        JPanel center = new JPanel(new BorderLayout());
        center.setOpaque(false);
        center.setBorder(BorderFactory.createEmptyBorder(12, 0, 0, 0));
        status.setBorder(BorderFactory.createEmptyBorder(0, 2, 8, 0));
        center.add(status, BorderLayout.NORTH);
        grid.setOpaque(false);
        JPanel wrap = new JPanel(new BorderLayout());
        wrap.setOpaque(false);
        wrap.add(grid, BorderLayout.NORTH);
        footer.setOpaque(false);
        footer.setBorder(BorderFactory.createEmptyBorder(12, 0, 16, 0));
        loadMore = new Widgets.MButton("加载更多", Widgets.MButton.Kind.OUTLINE);
        ((JButton) loadMore).addActionListener(e -> { shown = Math.min(HistoryStore.entries.size(), shown + PAGE); render(); });
        footer.add(loadMore);
        wrap.add(footer, BorderLayout.CENTER);
        center.add(UI.scroll(wrap), BorderLayout.CENTER);
        root.add(center, BorderLayout.CENTER);
        reload();
    }

    public void reload() {
        HistoryStore.load();
        shown = PAGE;
        render();
    }

    private void render() {
        grid.removeAll();
        int total = HistoryStore.entries.size();
        status.setText(total == 0 ? "还没有生成记录，去「生成」页创作第一张图吧"
                : "共 " + total + " 条生成记录 · 已显示 " + Math.min(shown, total) + " 条");
        List<HistoryStore.Entry> slice = HistoryStore.entries.subList(0, Math.min(shown, total));
        for (HistoryStore.Entry e : slice) grid.add(new HistoryCard(e));
        if (total == 0) {
            JLabel empty = UI.label("生成完成的图片会自动出现在这里", Theme.medium(12f), Theme.MUTED);
            empty.setHorizontalAlignment(SwingConstants.CENTER);
            grid.setLayout(new GridLayout(1, 1));
            grid.add(empty);
        } else {
            grid.setLayout(new GridLayout(0, 2, 9, 9));
            if (grid.getComponentCount() % 2 == 1) grid.add(new JPanel() {{ setOpaque(false); }});
        }
        footer.setVisible(shown < total);
        grid.revalidate(); grid.repaint(); root.revalidate(); root.repaint();
    }

    class HistoryCard extends JPanel {
        final HistoryStore.Entry e;
        BufferedImage image;
        final JComponent preview;

        HistoryCard(HistoryStore.Entry e) {
            this.e = e;
            setOpaque(false);
            setLayout(new BorderLayout(0, 5));
            setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));
            setPreferredSize(new Dimension(170, 230));
            preview = new JComponent() {
                boolean hover;
                {
                    setPreferredSize(new Dimension(150, 140));
                    setMinimumSize(new Dimension(120, 120));
                    setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
                    addMouseListener(new MouseAdapter() {
                        public void mouseEntered(MouseEvent ex) { hover = true; repaint(); }
                        public void mouseExited(MouseEvent ex) { hover = false; repaint(); }
                        public void mouseClicked(MouseEvent ex) {
                            if (image == null) { UI.toast(root, "图片文件不存在"); return; }
                            ImageViewer.show(root, image, e.modelName == null ? "生成记录" : e.modelName);
                        }
                    });
                }
                @Override protected void paintComponent(Graphics g) {
                    Graphics2D g2 = Theme.g2(g);
                    Theme.fillRound(g2, 0, 0, getWidth(), getHeight(), 12, new Color(0x0E1022));
                    if (image != null) UI.drawCover(g2, image, 0, 0, getWidth(), getHeight(), 12);
                    else {
                        Icons.paint(g2, Icons.IMAGE, getWidth() / 2 - 14, getHeight() / 2 - 14, 28, new Color(0x4A4F78), 1.6f);
                    }
                    if (hover) Theme.drawRound(g2, 0, 0, getWidth() - 1, getHeight() - 1, 12, Theme.PRIMARY, 1.5f);
                    g2.dispose();
                }
            };
            add(preview, BorderLayout.CENTER);

            JPanel info = UI.vbox();
            String p = e.prompt == null || e.prompt.isBlank() ? "(无提示词)" : e.prompt.replace('\n', ' ');
            if (p.length() > 30) p = p.substring(0, 29) + "…";
            JLabel promptLabel = UI.label(p, Theme.medium(10.5f), Theme.TEXT);
            promptLabel.setToolTipText(e.prompt);
            info.add(promptLabel);
            info.add(Box.createVerticalStrut(3));
            String mode = "img2img".equals(e.mode) ? "图生图" : "文生图";
            String lora = e.lora == null || e.lora.isBlank() ? "" : " · LoRA";
            info.add(UI.label(mode + lora + " · " + e.width + "×" + e.height, Theme.regular(9.5f), Theme.MUTED));
            info.add(Box.createVerticalStrut(2));
            info.add(UI.label(new SimpleDateFormat("MM-dd HH:mm").format(new Date(e.ts)), Theme.regular(9.5f), new Color(0x70749A)));

            JPanel actions = new JPanel(new GridLayout(1, 2, 6, 0));
            actions.setOpaque(false);
            actions.setBorder(BorderFactory.createEmptyBorder(5, 0, 0, 0));
            Widgets.MButton reuse = new Widgets.MButton("复用", Widgets.MButton.Kind.TONAL);
            reuse.setFont(Theme.bold(10.5f));
            reuse.setBorder(BorderFactory.createEmptyBorder(6, 8, 6, 8));
            reuse.addActionListener(ex -> {
                win.generateScreen.applyHistory(e);
                win.switchTo(1);
                UI.toast(root, "已载入历史参数");
            });
            Widgets.MButton del = new Widgets.MButton("删除", Widgets.MButton.Kind.GHOST);
            del.setFont(Theme.bold(10.5f));
            del.setForeground(Theme.RED);
            del.setBorder(BorderFactory.createEmptyBorder(6, 8, 6, 8));
            del.addActionListener(ex -> {
                int r = JOptionPane.showConfirmDialog(root, "删除这张图片和本地历史记录？", "删除历史",
                        JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE);
                if (r != JOptionPane.YES_OPTION) return;
                HistoryStore.remove(e, true);
                images.remove(e.file);
                reload();
            });
            actions.add(reuse); actions.add(del);
            info.add(actions);
            add(info, BorderLayout.SOUTH);

            pool.submit(() -> {
                try {
                    java.nio.file.Path pth = e.path();
                    if (!Files.isRegularFile(pth)) return;
                    BufferedImage img = ImageIO.read(pth.toFile());
                    if (img == null) return;
                    synchronized (images) { images.put(e.file, img); }
                    SwingUtilities.invokeLater(() -> { image = img; repaint(); });
                } catch (Exception ignored) {}
            });
            BufferedImage cached;
            synchronized (images) { cached = images.get(e.file); }
            if (cached != null) image = cached;
        }

        @Override protected void paintComponent(Graphics g) {
            Graphics2D g2 = Theme.g2(g);
            Theme.fillRound(g2, 0, 0, getWidth() - 1, getHeight() - 1, Theme.RADIUS, Theme.CARD);
            g2.dispose();
            super.paintComponent(g);
        }
    }

    @Override public JComponent root() { return root; }
    @Override public void onShow() { reload(); }
}
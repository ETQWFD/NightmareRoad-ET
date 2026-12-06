package com.nigtm.desktop.ui;

import com.nigtm.desktop.core.AppEnv;
import com.nigtm.desktop.core.GalleryClient;
import com.nigtm.desktop.core.Prefs;

import javax.imageio.ImageIO;
import javax.swing.*;
import java.awt.*;
import java.awt.event.*;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.nio.file.*;
import java.util.*;
import java.util.List;
import java.util.concurrent.*;

/** 图片社区：一次索引 + 缩略图分批懒加载，打开即出图。 */
public class GalleryScreen implements Page {
    private static final int PAGE = 30;
    private final JPanel root = new JPanel(new BorderLayout());
    private final JPanel grid = new JPanel(new GridLayout(0, 3, 8, 8));
    private final JLabel status = UI.label("", Theme.regular(11f), Theme.MUTED);
    private final JPanel footer = UI.vbox();
    private List<GalleryClient.Item> items = List.of();
    private int shown;
    private boolean loading;
    private boolean lastBlur = Prefs.getBool("gallery_blur", true);
    private JComponent loadMore;
    private final ExecutorService pool = Executors.newFixedThreadPool(6, r -> {
        Thread t = new Thread(r, "thumb"); t.setDaemon(true); return t;
    });
    private static final Map<String, BufferedImage> MEM = Collections.synchronizedMap(new LinkedHashMap<>(64, 0.75f, true) {
        protected boolean removeEldestEntry(Map.Entry<String, BufferedImage> e) { return size() > 240; }
    });

    public GalleryScreen(MainWindow win) {
        root.setOpaque(false);
        root.setBorder(BorderFactory.createEmptyBorder(14, 18, 0, 14));

        JPanel head = new JPanel(new BorderLayout());
        head.setOpaque(false);
        JPanel left = UI.vbox();
        left.add(UI.title("图片社区"));
        left.add(Box.createVerticalStrut(3));
        left.add(UI.sub("NIGTM 创作者作品 · 缩略图秒开"));
        head.add(left, BorderLayout.WEST);
        JComponent refresh = new JComponent() {
            boolean hover, spin;
            {
                setPreferredSize(new Dimension(36, 36));
                setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
                addMouseListener(new MouseAdapter() {
                    public void mouseEntered(MouseEvent e) { hover = true; repaint(); }
                    public void mouseExited(MouseEvent e) { hover = false; repaint(); }
                    public void mouseClicked(MouseEvent e) { load(true); }
                });
            }
            @Override protected void paintComponent(Graphics g) {
                Graphics2D g2 = Theme.g2(g);
                if (hover) Theme.fillRound(g2, 0, 0, getWidth(), getHeight(), 12, Theme.CARD);
                Icons.paint(g2, Icons.REFRESH, getWidth() / 2 - 9, getHeight() / 2 - 9, 18, hover ? Theme.TEXT : Theme.MUTED, 1.7f);
                g2.dispose();
            }
        };
        head.add(refresh, BorderLayout.EAST);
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
        footer.setVisible(false);
        loadMore = new Widgets.MButton("加载更多", Widgets.MButton.Kind.OUTLINE);
        ((JButton) loadMore).addActionListener(e -> { shown = Math.min(items.size(), shown + PAGE); render(); });
        footer.add(loadMore);
        wrap.add(footer, BorderLayout.CENTER);
        center.add(UI.scroll(wrap), BorderLayout.CENTER);
        root.add(center, BorderLayout.CENTER);

        status.setText("正在连接图片社区…");
        load(false);
    }

    @Override public JComponent root() { return root; }

    @Override public void onShow() {
        boolean b = Prefs.getBool("gallery_blur", true);
        if (b != lastBlur) { lastBlur = b; render(); }
        if (items.isEmpty() && !loading) load(false);
    }

    private void load(boolean force) {
        if (loading) return;
        loading = true;
        status.setText(force ? "正在刷新…" : "正在载入索引…");
        new Thread(() -> {
            try {
                List<GalleryClient.Item> list = GalleryClient.list(force);
                SwingUtilities.invokeLater(() -> {
                    items = list;
                    shown = Math.min(PAGE, items.size());
                    loading = false;
                    render();
                });
            } catch (Exception e) {
                SwingUtilities.invokeLater(() -> {
                    loading = false;
                    status.setText("加载失败：" + (e.getMessage() == null ? "网络错误" : e.getMessage()));
                    status.setForeground(Theme.RED);
                });
            }
        }, "gallery-list").start();
    }

    private void render() {
        grid.removeAll();
        status.setForeground(Theme.MUTED);
        status.setText("共 " + items.size() + " 张作品 · 已显示 " + shown + " 张 · 点击查看原图");
        List<GalleryClient.Item> slice = items.subList(0, Math.min(shown, items.size()));
        for (GalleryClient.Item it : slice) {
            ThumbCard c = new ThumbCard(it);
            grid.add(c);
            loadThumb(c);
        }
        // 保证网格至少 3 行高度，避免空态塌陷
        while (grid.getComponentCount() < 9) grid.add(new JPanel() {{ setOpaque(false); }});
        footer.setVisible(shown < items.size());
        grid.revalidate();
        grid.repaint();
        root.revalidate();
    }

    private Path thumbFile(GalleryClient.Item it) {
        return AppEnv.dataDir.resolve("cache/thumbs").resolve(it.stem().replace('/', '_') + ".v2.jpg");
    }

    private void loadThumb(ThumbCard card) {
        String key = card.item.stem();
        BufferedImage mem = MEM.get(key);
        if (mem != null) {
            card.image = mem;
            card.blurred = Prefs.getBool("gallery_blur", true) ? card.blur(mem) : null;
            card.repaint();
            return;
        }
        try {
            Path f = thumbFile(card.item);
            if (Files.isRegularFile(f)) {
                BufferedImage img = ImageIO.read(f.toFile());
                if (img != null) {
                    MEM.put(key, img);
                    card.image = img;
                    card.blurred = Prefs.getBool("gallery_blur", true) ? card.blur(img) : null;
                    card.repaint();
                    return;
                }
            }
        } catch (Exception ignored) {}
        pool.submit(() -> {
            BufferedImage img = GalleryClient.image(card.item.thumbs, 9);
            if (img == null) img = GalleryClient.image(card.item.pngs, 12);
            if (img == null) return;
            MEM.put(key, img);
            try {
                Path f = thumbFile(card.item);
                Files.createDirectories(f.getParent());
                if (!Files.exists(f)) ImageIO.write(img, "jpg", f.toFile());
            } catch (Exception ignored) {}
            final BufferedImage done = img;
            SwingUtilities.invokeLater(() -> {
                card.image = done;
                card.blurred = Prefs.getBool("gallery_blur", true) ? card.blur(done) : null;
                card.repaint();
            });
        });
    }

    /** 代码式网格缩略图。 */
    class ThumbCard extends JComponent {
        final GalleryClient.Item item;
        BufferedImage image;
        BufferedImage blurred;
        boolean hover;

        ThumbCard(GalleryClient.Item item) {
            this.item = item;
            setPreferredSize(new Dimension(112, 112));
            setMinimumSize(new Dimension(72, 72));
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            addMouseListener(new MouseAdapter() {
                public void mouseEntered(MouseEvent e) { hover = true; repaint(); }
                public void mouseExited(MouseEvent e) { hover = false; repaint(); }
                public void mouseClicked(MouseEvent e) {
                    if (Prefs.getBool("gallery_blur", true)) {
                        int r = JOptionPane.showConfirmDialog(root,
                                "该作品来自公开社区，可能包含成人向内容。\n是否查看原图？",
                                "内容提示", JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE);
                        if (r != JOptionPane.YES_OPTION) return;
                    }
                    ImageViewer.showItem(root, item);
                }
            });
        }

        @Override protected void paintComponent(Graphics g) {
            Graphics2D g2 = Theme.g2(g);
            int w = getWidth(), h = getHeight();
            Shape clip = new RoundRectangle2D.Double(0, 0, w, h, 14, 14);
            Shape old = g2.getClip();
            g2.clip(clip);
            boolean blur = Prefs.getBool("gallery_blur", true);
            if (blur) {
                if (blurred != null) {
                    UI.drawCover(g2, blurred, 0, 0, w, h, 14);
                } else if (image != null) {
                    UI.drawCover(g2, image, 0, 0, w, h, 14);
                } else {
                    GradientPaint gp = new GradientPaint(0, 0, HomeScreen.grad(item.stem(), 0), w, h, HomeScreen.grad(item.stem(), 1));
                    g2.setPaint(gp);
                    g2.fillRect(0, 0, w, h);
                }
                g2.setColor(new Color(8, 9, 18, 120));
                g2.fillRect(0, 0, w, h);
                Icons.paint(g2, Icons.LOCK, w / 2 - 10, h / 2 - 22, 20, new Color(255, 255, 255, 220), 1.7f);
                g2.setFont(Theme.medium(9.5f));
                g2.setColor(new Color(255, 255, 255, 220));
                String tip = "内容已保护";
                FontMetrics fm2 = g2.getFontMetrics();
                g2.drawString(tip, (w - fm2.stringWidth(tip)) / 2, h / 2 + 10);
                g2.setColor(new Color(255, 255, 255, 150));
                g2.setFont(Theme.regular(8.5f));
                String tip2 = "点击查看";
                FontMetrics fm3 = g2.getFontMetrics();
                g2.drawString(tip2, (w - fm3.stringWidth(tip2)) / 2, h / 2 + 24);
            } else if (image != null) {
                UI.drawCover(g2, image, 0, 0, w, h, 14);
            } else {
                GradientPaint gp = new GradientPaint(0, 0, HomeScreen.grad(item.stem(), 0), w, h, HomeScreen.grad(item.stem(), 1));
                g2.setPaint(gp);
                g2.fillRect(0, 0, w, h);
                g2.setColor(new Color(255, 255, 255, 60));
                g2.setFont(Theme.bold(20f));
                String ini = HomeScreen.initials(item.stem());
                FontMetrics fm = g2.getFontMetrics();
                g2.drawString(ini, (w - fm.stringWidth(ini)) / 2, (h - fm.getHeight()) / 2 + fm.getAscent());
                g2.setColor(new Color(255, 255, 255, 26));
                g2.fillRect(0, 0, w, h);
            }
            // 底部作者条
            GradientPaint gp2 = new GradientPaint(0, h - 44, new Color(0, 0, 0, 0), 0, h, new Color(0, 0, 0, 170));
            g2.setPaint(gp2);
            g2.fillRect(0, h - 44, w, 44);
            g2.setFont(Theme.medium(9.5f));
            g2.setColor(new Color(255, 255, 255, 210));
            String author = "@" + item.author;
            g2.drawString(author, 8, h - 9);
            g2.setClip(old);
            if (hover) Theme.drawRound(g2, 0, 0, w - 1, h - 1, 14, Theme.PRIMARY, 1.6f);
            g2.dispose();
        }

        private BufferedImage blur(BufferedImage src) {
            // 模糊图只用于 112px 网格，不需要保留 768px 原尺寸；否则 30 张
            // 卡片会额外占几十 MB，切换页面还会卡一下。
            int bw = Math.min(192, Math.max(1, src.getWidth()));
            int bh = Math.max(1, src.getHeight() * bw / Math.max(1, src.getWidth()));
            BufferedImage small = new BufferedImage(14, Math.max(8, bh * 14 / Math.max(1, bw)), BufferedImage.TYPE_INT_RGB);
            Graphics2D g = small.createGraphics();
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g.drawImage(src, 0, 0, small.getWidth(), small.getHeight(), null);
            g.dispose();
            BufferedImage out = new BufferedImage(bw, bh, BufferedImage.TYPE_INT_RGB);
            Graphics2D g2 = out.createGraphics();
            g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            g2.drawImage(small, 0, 0, out.getWidth(), out.getHeight(), null);
            g2.dispose();
            return out;
        }
    }
}

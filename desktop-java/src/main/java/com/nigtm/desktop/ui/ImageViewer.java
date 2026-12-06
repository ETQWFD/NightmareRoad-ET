package com.nigtm.desktop.ui;

import com.nigtm.desktop.core.AppEnv;
import com.nigtm.desktop.core.GalleryClient;

import javax.imageio.ImageIO;
import javax.swing.*;
import java.awt.*;
import java.awt.event.*;
import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.file.Files;

/** 全屏图片查看器：缩放适配、保存、关闭。 */
public final class ImageViewer {
    public static void show(Component parent, BufferedImage img, String title) {
        open(parent, img, title, null, null);
    }

    public static void showItem(Component parent, GalleryClient.Item item) {
        open(parent, null, item.title == null || item.title.isBlank() ? item.stem() : item.title, item, null);
    }

    private static void open(Component parent, BufferedImage img, String title, GalleryClient.Item item, String unused) {
        Window owner = SwingUtilities.getWindowAncestor(parent);
        JDialog dlg = new JDialog(owner, Dialog.ModalityType.APPLICATION_MODAL);
        dlg.setUndecorated(true);
        dlg.setBackground(new Color(0, 0, 0, 210));

        JPanel root = new JPanel(new BorderLayout()) {
            /** 首帧占位图（生成结果）；社区原图始终从 client property 读取。 */
            final BufferedImage placeholder = img;
            @Override protected void paintComponent(Graphics g) {
                Graphics2D g2 = Theme.g2(g);
                g2.setColor(new Color(0x07080F));
                g2.fillRect(0, 0, getWidth(), getHeight());
                // 旧版把 image 保存在匿名类字段里，社区原图加载完只写了
                // client property，字段永远是 null，于是全屏查看器一直停在
                // “正在加载原图…”。这里每一帧都重新取当前图片。
                BufferedImage image = (BufferedImage) getClientProperty("img");
                if (image == null) image = placeholder;
                if (image != null) {
                    UI.drawContain(g2, image, 10, 56, getWidth() - 20, getHeight() - 118);
                } else {
                    g2.setColor(Theme.MUTED);
                    g2.setFont(Theme.medium(13f));
                    String t = "正在加载原图…";
                    FontMetrics fm = g2.getFontMetrics();
                    g2.drawString(t, (getWidth() - fm.stringWidth(t)) / 2, getHeight() / 2);
                }
                // 顶部渐变
                GradientPaint gp = new GradientPaint(0, 0, new Color(0, 0, 0, 180), 0, 64, new Color(0, 0, 0, 0));
                g2.setPaint(gp);
                g2.fillRect(0, 0, getWidth(), 64);
                g2.dispose();
            }
        };
        root.setOpaque(false);
        root.setLayout(new BorderLayout());
        root.setBorder(BorderFactory.createLineBorder(new Color(0x2A2E4D), 1));

        JPanel top = new JPanel(new BorderLayout());
        top.setOpaque(false);
        top.setBorder(BorderFactory.createEmptyBorder(14, 18, 8, 10));
        JLabel t = UI.label(title, Theme.bold(14f), Theme.TEXT);
        top.add(t, BorderLayout.WEST);
        JPanel btns = UI.hbox();
        JComponent save = iconButton(Icons.DOWNLOAD, () -> {
            BufferedImage cur = (BufferedImage) root.getClientProperty("img");
            if (cur == null) { UI.toast(root, "图片还在加载"); return; }
            JFileChooser fc = new JFileChooser();
            fc.setSelectedFile(new File((title.isBlank() ? "NIGTM" : title.replaceAll("[\\\\/:*?\"<>|]", "_")) + ".png"));
            if (fc.showSaveDialog(root) == JFileChooser.APPROVE_OPTION) {
                try { ImageIO.write(cur, "png", fc.getSelectedFile()); UI.toast(root, "已保存"); }
                catch (Exception e) { UI.toast(root, "保存失败"); }
            }
        });
        JComponent close = iconButton(Icons.CLOSE, dlg::dispose);
        btns.add(save);
        btns.add(Box.createHorizontalStrut(6));
        btns.add(close);
        top.add(btns, BorderLayout.EAST);
        root.add(top, BorderLayout.NORTH);

        if (item == null && img != null) root.putClientProperty("img", img);

        dlg.setContentPane(root);
        Rectangle screen = GraphicsEnvironment.getLocalGraphicsEnvironment().getMaximumWindowBounds();
        dlg.setBounds(screen.x, screen.y, screen.width, screen.height);
        dlg.addKeyListener(new KeyAdapter() { public void keyPressed(KeyEvent e) { if (e.getKeyCode() == KeyEvent.VK_ESCAPE) dlg.dispose(); } });
        root.addMouseListener(new MouseAdapter() { public void mouseClicked(MouseEvent e) {
            if (e.getY() < 70 || e.getY() > dlg.getHeight() - 60) dlg.dispose();
        } });

        if (item != null) {
            new Thread(() -> {
                // 先拿 768px 缩略图占位，避免全屏窗口长时间只有一句加载提示；
                // 原图随后替换，不覆盖已经到达的原图。
                BufferedImage quick = GalleryClient.image(item.thumbs);
                if (quick != null) {
                    SwingUtilities.invokeLater(() -> {
                        if (root.getClientProperty("img") == null) {
                            root.putClientProperty("img", quick);
                            root.repaint();
                        }
                    });
                }
                BufferedImage full = GalleryClient.image(item.pngs);
                SwingUtilities.invokeLater(() -> {
                    if (full == null) {
                        if (quick == null) UI.toast(root, "原图加载失败，请检查网络");
                        return;
                    }
                    root.putClientProperty("img", full);
                    root.repaint();
                });
            }, "img-full").start();
        }
        dlg.setVisible(true);
    }

    private static JComponent iconButton(int icon, Runnable action) {
        JComponent b = new JComponent() {
            boolean hover;
            {
                setPreferredSize(new Dimension(32, 32));
                setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
                addMouseListener(new MouseAdapter() {
                    public void mouseEntered(MouseEvent e) { hover = true; repaint(); }
                    public void mouseExited(MouseEvent e) { hover = false; repaint(); }
                    public void mouseClicked(MouseEvent e) { action.run(); }
                });
            }
            @Override protected void paintComponent(Graphics g) {
                Graphics2D g2 = Theme.g2(g);
                if (hover) Theme.fillRound(g2, 0, 0, getWidth(), getHeight(), 10, new Color(255, 255, 255, 22));
                Icons.paint(g2, icon, getWidth() / 2 - 8, getHeight() / 2 - 8, 16, Theme.TEXT, 1.7f);
                g2.dispose();
            }
        };
        return b;
    }
}

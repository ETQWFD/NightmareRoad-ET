package com.nigtm.desktop.ui;

import javax.swing.*;
import javax.swing.plaf.basic.BasicScrollBarUI;
import java.awt.*;
import java.awt.event.*;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;

/** 页面级通用组件与绘制工具。 */
public final class UI {

    public static JLabel label(String text, Font f, Color c) {
        JLabel l = new JLabel(text);
        l.setFont(f);
        l.setForeground(c);
        return l;
    }

    public static JLabel title(String text) {
        return label(text, Theme.bold(26f), Theme.TEXT);
    }

    public static JLabel sub(String text) {
        return label(text, Theme.regular(12f), Theme.MUTED);
    }

    public static JPanel vbox() {
        JPanel p = new JPanel() {
            @Override protected void addImpl(Component comp, Object constraints, int index) {
                super.addImpl(comp, constraints, index);
                if (comp instanceof JComponent jc) jc.setAlignmentX(Component.LEFT_ALIGNMENT);
            }
        };
        p.setOpaque(false);
        p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));
        return p;
    }

    public static JPanel hbox() {
        JPanel p = new JPanel();
        p.setOpaque(false);
        p.setLayout(new BoxLayout(p, BoxLayout.X_AXIS));
        return p;
    }

    public static void gap(JPanel box, int h) {
        box.add(Box.createVerticalStrut(h));
    }

    public static JComponent row(Component... comps) {
        JPanel p = hbox();
        for (Component c : comps) {
            if (c instanceof JComponent jc) jc.setAlignmentY(Component.CENTER_ALIGNMENT);
            p.add(c);
        }
        return p;
    }

    public static JScrollPane scroll(JComponent view) {
        JScrollPane sp = new JScrollPane(view);
        sp.setBorder(null);
        sp.setOpaque(false);
        sp.getViewport().setOpaque(false);
        sp.getViewport().setBackground(Theme.BG);
        sp.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        sp.getVerticalScrollBar().setUnitIncrement(22);
        sp.getVerticalScrollBar().setOpaque(false);
        sp.getVerticalScrollBar().setBackground(Theme.BG);
        sp.getVerticalScrollBar().setPreferredSize(new Dimension(6, 10));
        sp.getVerticalScrollBar().setUI(new BasicScrollBarUI() {
            protected void configureScrollBarColors() { thumbColor = new Color(0x3A3F63); trackColor = new Color(0, 0, 0, 0); }
            protected JButton createDecreaseButton(int o) { return zeroButton(); }
            protected JButton createIncreaseButton(int o) { return zeroButton(); }
            private JButton zeroButton() {
                JButton b = new JButton(); b.setPreferredSize(new Dimension(0, 0)); b.setMinimumSize(new Dimension(0, 0)); return b;
            }
            protected void paintThumb(Graphics g, JComponent c, Rectangle r) {
                Graphics2D g2 = Theme.g2(g);
                Theme.fillRound(g2, r.x + 1, r.y + 2, r.width - 2, r.height - 4, 3, thumbColor);
                g2.dispose();
            }
            protected void paintTrack(Graphics g, JComponent c, Rectangle r) {}
        });
        return sp;
    }

    /** 覆盖式绘制“封面”图片（等比裁切）。 */
    public static void drawCover(Graphics2D g, BufferedImage img, int x, int y, int w, int h, int radius) {
        Shape clip = new RoundRectangle2D.Double(x, y, w, h, radius, radius);
        Shape old = g.getClip();
        g.clip(clip);
        double s = Math.max(w / (double) img.getWidth(), h / (double) img.getHeight());
        int iw = (int) Math.ceil(img.getWidth() * s), ih = (int) Math.ceil(img.getHeight() * s);
        g.drawImage(img, x + (w - iw) / 2, y + (h - ih) / 2, iw, ih, null);
        g.setClip(old);
    }

    public static void drawContain(Graphics2D g, BufferedImage img, int x, int y, int w, int h) {
        double s = Math.min(w / (double) img.getWidth(), h / (double) img.getHeight());
        int iw = (int) (img.getWidth() * s), ih = (int) (img.getHeight() * s);
        g.drawImage(img, x + (w - iw) / 2, y + (h - ih) / 2, iw, ih, null);
    }

    public static class MTextArea extends JTextArea {
        private final String hint;
        public MTextArea(String hint) {
            this.hint = hint;
            setOpaque(false);
            setLineWrap(true);
            setWrapStyleWord(true);
            setFont(Theme.regular(13f));
            setForeground(Theme.TEXT);
            setCaretColor(Theme.PRIMARY);
            setSelectionColor(new Color(0x3A3F63));
            setBorder(BorderFactory.createEmptyBorder(10, 12, 10, 12));
        }
        @Override protected void paintComponent(Graphics g) {
            Graphics2D g2 = Theme.g2(g);
            Theme.fillRound(g2, 0, 0, getWidth() - 1, getHeight() - 1, 14, Theme.CARD);
            Theme.drawRound(g2, 0, 0, getWidth() - 1, getHeight() - 1, 14, Theme.OUTLINE, 1f);
            g2.dispose();
            super.paintComponent(g);
            if (getText().isEmpty() && hint != null) {
                Graphics2D g3 = Theme.g2(g);
                g3.setColor(Theme.MUTED);
                g3.setFont(getFont());
                g3.drawString(hint, 13, 22);
                g3.dispose();
            }
        }
    }

    /** 轻量 Toast。 */
    public static void toast(Component parent, String text) {
        Window w = SwingUtilities.getWindowAncestor(parent);
        if (w == null) return;
        JWindow win = new JWindow(w);
        JLabel l = new JLabel(text);
        l.setFont(Theme.medium(12.5f));
        l.setForeground(Theme.TEXT);
        l.setBorder(BorderFactory.createEmptyBorder(10, 18, 10, 18));
        JPanel p = new JPanel(new BorderLayout()) {
            @Override protected void paintComponent(Graphics g) {
                Graphics2D g2 = Theme.g2(g);
                Theme.fillRound(g2, 0, 0, getWidth() - 1, getHeight() - 1, 18, new Color(0x2A2E4D));
                g2.dispose();
            }
        };
        p.setOpaque(false);
        p.add(l);
        win.setContentPane(p);
        win.pack();
        Point loc = w.getLocationOnScreen();
        win.setLocation(loc.x + (w.getWidth() - win.getWidth()) / 2, loc.y + w.getHeight() - 150);
        win.setAlwaysOnTop(true);
        win.setVisible(true);
        new Timer(1800, e -> win.dispose()).start();
    }

    public static void applyGlobalDefaults() {
        UIManager.put("Panel.background", Theme.BG);
        UIManager.put("OptionPane.background", Theme.SURFACE);
        UIManager.put("OptionPane.messageForeground", Theme.TEXT);
        UIManager.put("Label.foreground", Theme.TEXT);
        UIManager.put("Label.font", Theme.regular(13f));
        UIManager.put("Button.font", Theme.bold(13f));
        UIManager.put("ComboBox.font", Theme.regular(13f));
        UIManager.put("ComboBox.background", Theme.CARD);
        UIManager.put("ComboBox.foreground", Theme.TEXT);
        UIManager.put("ComboBox.selectionBackground", Theme.CARD_HI);
        UIManager.put("ComboBox.selectionForeground", Theme.TEXT);
        UIManager.put("TextField.font", Theme.regular(13f));
        UIManager.put("ToolTip.background", Theme.CARD_HI);
        UIManager.put("ToolTip.foreground", Theme.TEXT);
        UIManager.put("ScrollBar.width", 6);
    }

    public static JComponent divider() {
        JPanel p = new JPanel() {
            @Override protected void paintComponent(Graphics g) {
                g.setColor(Theme.OUTLINE);
                g.fillRect(0, getHeight() / 2, getWidth(), 1);
            }
        };
        p.setOpaque(false);
        p.setMaximumSize(new Dimension(Integer.MAX_VALUE, 1));
        p.setPreferredSize(new Dimension(10, 1));
        return p;
    }
}

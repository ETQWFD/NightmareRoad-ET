package com.nigtm.desktop.ui;

import javax.swing.*;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import java.awt.*;
import java.awt.event.*;
import java.awt.geom.*;
import java.util.function.Consumer;

/** 一组手绘 Material 风格控件，避免 Swing 默认外观发灰。 */
public final class Widgets {

    public static class RoundPanel extends JPanel {
        public Color fill = Theme.CARD;
        public Color border = null;
        public int radius = Theme.RADIUS;
        public RoundPanel(LayoutManager lm) { super(lm); setOpaque(false); }
        @Override protected void paintComponent(Graphics g) {
            Graphics2D g2 = Theme.g2(g);
            Theme.fillRound(g2, 0, 0, getWidth() - 1, getHeight() - 1, radius, fill);
            if (border != null) Theme.drawRound(g2, 0, 0, getWidth() - 1, getHeight() - 1, radius, border, 1f);
            g2.dispose();
            super.paintComponent(g);
        }
    }

    public static class MButton extends JButton {
        public enum Kind { PRIMARY, TONAL, GHOST, OUTLINE, DANGER }
        private final Kind kind;
        private boolean hover, press;
        public MButton(String text, Kind kind) {
            super(text);
            this.kind = kind;
            setOpaque(false);
            setContentAreaFilled(false);
            setBorderPainted(false);
            setFocusPainted(false);
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            setFont(Theme.bold(13.5f));
            setForeground(kind == Kind.PRIMARY ? Theme.ON_PRIMARY : Theme.TEXT);
            setBorder(BorderFactory.createEmptyBorder(9, 18, 9, 18));
            addMouseListener(new MouseAdapter() {
                public void mouseEntered(MouseEvent e) { hover = true; repaint(); }
                public void mouseExited(MouseEvent e) { hover = false; press = false; repaint(); }
                public void mousePressed(MouseEvent e) { press = true; repaint(); }
                public void mouseReleased(MouseEvent e) { press = false; repaint(); }
            });
        }
        public MButton(String text) { this(text, Kind.TONAL); }
        @Override public void paintComponent(Graphics g) {
            Graphics2D g2 = Theme.g2(g);
            int w = getWidth(), h = getHeight();
            Color bg, fg = getForeground();
            switch (kind) {
                case PRIMARY -> { bg = hover ? new Color(0xFFF1D8) : Theme.PRIMARY; fg = Theme.ON_PRIMARY; }
                case TONAL -> { bg = hover ? Theme.CARD_HI : Theme.CARD; fg = Theme.TEXT; }
                case GHOST -> { bg = hover ? new Color(255, 255, 255, 14) : new Color(0, 0, 0, 0); fg = Theme.TEXT; }
                case OUTLINE -> { bg = hover ? new Color(255, 255, 255, 10) : new Color(0, 0, 0, 0); fg = Theme.TEXT; }
                default -> { bg = new Color(0x5A2330); fg = Theme.RED; }
            }
            if (!isEnabled()) { bg = new Color(bg.getRed(), bg.getGreen(), bg.getBlue(), 90); fg = Theme.MUTED; }
            if (press && isEnabled()) bg = bg.darker();
            Theme.fillRound(g2, 0, 0, w - 1, h - 1, h, bg);
            if (kind == Kind.OUTLINE) Theme.drawRound(g2, 0, 0, w - 1, h - 1, h, Theme.OUTLINE, 1f);
            g2.setFont(getFont());
            g2.setColor(fg);
            FontMetrics fm = g2.getFontMetrics();
            String text = getText();
            int tx = (w - fm.stringWidth(text)) / 2;
            int ty = (h - fm.getHeight()) / 2 + fm.getAscent();
            g2.drawString(text, tx, ty);
            g2.dispose();
        }
    }

    public static class TextField extends JTextField {
        private String hint;
        private boolean focused;
        public TextField(String hint) {
            this.hint = hint;
            setOpaque(false);
            setBorder(BorderFactory.createEmptyBorder(11, 14, 11, 14));
            setFont(Theme.regular(13.5f));
            setForeground(Theme.TEXT);
            setCaretColor(Theme.PRIMARY);
            setSelectionColor(new Color(0x3A3F63));
            addFocusListener(new FocusAdapter() {
                public void focusGained(FocusEvent e) { focused = true; repaint(); }
                public void focusLost(FocusEvent e) { focused = false; repaint(); }
            });
        }
        public void setHint(String h) { hint = h; repaint(); }
        @Override protected void paintComponent(Graphics g) {
            Graphics2D g2 = Theme.g2(g);
            Theme.fillRound(g2, 0, 0, getWidth() - 1, getHeight() - 1, 14, Theme.CARD);
            Theme.drawRound(g2, 0, 0, getWidth() - 1, getHeight() - 1, 14,
                    focused ? Theme.PRIMARY : Theme.OUTLINE, focused ? 1.6f : 1f);
            g2.dispose();
            super.paintComponent(g);
            if (getText().isEmpty() && hint != null) {
                Graphics2D g3 = Theme.g2(g);
                g3.setColor(Theme.MUTED);
                g3.setFont(getFont());
                FontMetrics fm = g3.getFontMetrics();
                g3.drawString(hint, 14, (getHeight() - fm.getHeight()) / 2 + fm.getAscent());
                g3.dispose();
            }
        }
    }

    /** 透明输入框，仅绘制占位提示（外层容器负责背景）。 */
    public static class HintField extends JTextField {
        private final String hint;
        public HintField(String hint) {
            this.hint = hint;
            setOpaque(false);
            setBorder(BorderFactory.createEmptyBorder(11, 4, 11, 4));
            setFont(Theme.regular(13f));
            setForeground(Theme.TEXT);
            setCaretColor(Theme.PRIMARY);
            setSelectionColor(new Color(0x3A3F63));
        }
        @Override protected void paintComponent(Graphics g) {
            super.paintComponent(g);
            if (getText().isEmpty() && hint != null) {
                Graphics2D g2 = Theme.g2(g);
                g2.setColor(Theme.MUTED);
                g2.setFont(getFont());
                g2.drawString(hint, 4, getHeight() / 2 + g2.getFontMetrics().getAscent() / 2 - 2);
                g2.dispose();
            }
        }
    }

    public static class MSlider extends JComponent {
        private int min, max, value;
        private Consumer<Integer> onChange;
        private boolean drag;
        public MSlider(int min, int max, int value) {
            this.min = min; this.max = max; this.value = value;
            setPreferredSize(new Dimension(120, 34));
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            MouseAdapter ma = new MouseAdapter() {
                public void mousePressed(MouseEvent e) { drag = true; update(e); }
                public void mouseReleased(MouseEvent e) { drag = false; }
                public void mouseDragged(MouseEvent e) { if (drag) update(e); }
            };
            addMouseListener(ma);
            addMouseMotionListener(ma);
        }
        public void setOnChange(Consumer<Integer> c) { onChange = c; }
        public int getValue() { return value; }
        public void setValue(int v) { value = Math.max(min, Math.min(max, v)); repaint(); }
        private void update(MouseEvent e) {
            int pad = 14;
            double t = (e.getX() - pad) / (double) Math.max(1, getWidth() - pad * 2);
            int nv = (int) Math.round(min + Math.max(0, Math.min(1, t)) * (max - min));
            if (nv != value) { value = nv; repaint(); if (onChange != null) onChange.accept(value); }
        }
        @Override protected void paintComponent(Graphics g) {
            Graphics2D g2 = Theme.g2(g);
            int pad = 14, cy = getHeight() / 2;
            g2.setColor(Theme.OUTLINE);
            g2.setStroke(new BasicStroke(5, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            g2.drawLine(pad, cy, getWidth() - pad, cy);
            double t = (value - min) / (double) Math.max(1, max - min);
            int x = (int) (pad + t * (getWidth() - pad * 2));
            g2.setColor(Theme.PRIMARY);
            g2.drawLine(pad, cy, x, cy);
            g2.setColor(Theme.PRIMARY);
            g2.fillOval(x - 8, cy - 8, 16, 16);
            g2.dispose();
        }
    }

    public static class MToggle extends JComponent {
        private boolean on;
        private Consumer<Boolean> onChange;
        public MToggle(boolean on) { this.on = on; setPreferredSize(new Dimension(46, 26));
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            addMouseListener(new MouseAdapter() { public void mouseClicked(MouseEvent e) {
                MToggle.this.on = !MToggle.this.on; repaint(); if (onChange != null) onChange.accept(MToggle.this.on); } });
        }
        public void setOnChange(Consumer<Boolean> c) { onChange = c; }
        public boolean isOn() { return on; }
        @Override protected void paintComponent(Graphics g) {
            Graphics2D g2 = Theme.g2(g);
            g2.setColor(on ? Theme.PRIMARY : Theme.OUTLINE);
            g2.fillRoundRect(0, 0, getWidth(), getHeight(), getHeight(), getHeight());
            g2.setColor(on ? Theme.ON_PRIMARY : Theme.MUTED);
            int d = getHeight() - 6;
            g2.fillOval(on ? getWidth() - d - 3 : 3, 3, d, d);
            g2.dispose();
        }
    }

    /** 底部导航：四格图标 + 文字。 */
    public static class NavBar extends JPanel {
        public interface Listener { void onSelect(int index); }
        private int selected;
        private final String[] labels;
        public NavBar(int selected, String[] labels, Listener l) {
            this.selected = selected;
            this.labels = labels;
            setOpaque(false);
            setLayout(new GridLayout(1, labels.length));
            setPreferredSize(new Dimension(10, 66));
            for (int i = 0; i < labels.length; i++) {
                final int idx = i;
                JComponent item = new JComponent() {
                    boolean hover;
                    { setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
                      addMouseListener(new MouseAdapter() {
                          public void mouseEntered(MouseEvent e) { hover = true; repaint(); }
                          public void mouseExited(MouseEvent e) { hover = false; repaint(); }
                          public void mouseClicked(MouseEvent e) { l.onSelect(idx); }
                      }); }
                    @Override protected void paintComponent(Graphics g) {
                        Graphics2D g2 = Theme.g2(g);
                        boolean sel = idx == selected;
                        if (sel) Theme.fillRound(g2, getWidth()/2-30, 7, 60, 30, 15, new Color(0x2B3050));
                        Color c = sel ? Theme.PRIMARY : (hover ? Theme.TEXT : Theme.MUTED);
                        int icon = idx == 0 ? Icons.HOME : idx == 1 ? Icons.SPARK
                                : idx == 2 ? Icons.GALLERY : idx == 3 ? Icons.HISTORY
                                : idx == 4 ? Icons.GEAR : Icons.INFO;
                        Icons.paint(g2, icon, getWidth()/2 - 10, sel ? 12 : 13, 20, c, 1.8f);
                        g2.setFont(Theme.medium(11f));
                        g2.setColor(c);
                        FontMetrics fm = g2.getFontMetrics();
                        String s = labels[idx];
                        g2.drawString(s, (getWidth() - fm.stringWidth(s)) / 2, 58);
                        g2.dispose();
                    }
                };
                add(item);
            }
        }
    }

    public static JComponent hspacer() { JComponent c = new JComponent() {}; c.setPreferredSize(new Dimension(1, 1)); return c; }
}

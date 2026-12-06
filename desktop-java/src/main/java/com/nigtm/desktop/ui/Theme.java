package com.nigtm.desktop.ui;

import java.awt.*;
import java.util.HashSet;
import java.util.Set;

/** 与手机版一致的暗色 Material 配色与字体。 */
public final class Theme {
    public static final Color BG = new Color(0x0B0C16);
    public static final Color BG_2 = new Color(0x10122A);
    public static final Color SURFACE = new Color(0x171A30);
    public static final Color CARD = new Color(0x1C2038);
    public static final Color CARD_HI = new Color(0x252A49);
    public static final Color PRIMARY = new Color(0xF3E2C4);
    public static final Color GOLD = new Color(0xFFD27A);
    public static final Color ON_PRIMARY = new Color(0x141226);
    public static final Color TEXT = new Color(0xECEAF6);
    public static final Color MUTED = new Color(0x9C9AB8);
    public static final Color OUTLINE = new Color(0x2C3050);
    public static final Color GREEN = new Color(0x7EE0A3);
    public static final Color RED = new Color(0xFF8B8B);
    public static final Color BLUE = new Color(0x8FB7FF);

    public static final int RADIUS = 18;
    public static final int RADIUS_S = 12;

    private static String family;
    private static final Set<String> available = new HashSet<>();

    static {
        GraphicsEnvironment ge = GraphicsEnvironment.getLocalGraphicsEnvironment();
        for (String f : ge.getAvailableFontFamilyNames()) available.add(f);
        for (String want : new String[]{"Microsoft YaHei UI", "Microsoft YaHei", "PingFang SC",
                "Noto Sans CJK SC", "Source Han Sans SC", "WenQuanYi Micro Hei", "SansSerif"}) {
            if (available.contains(want)) { family = want; break; }
        }
        if (family == null) family = Font.SANS_SERIF;
    }

    public static Font font(int style, float size) {
        return new Font(family, style, 1).deriveFont(size);
    }
    public static Font regular(float s) { return font(Font.PLAIN, s); }
    public static Font medium(float s) { return font(Font.PLAIN, s); }
    public static Font bold(float s) { return font(Font.BOLD, s); }

    public static Graphics2D g2(Graphics g) {
        Graphics2D g2 = (Graphics2D) g.create();
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g2.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g2.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
        return g2;
    }

    public static void fillRound(Graphics2D g, int x, int y, int w, int h, int r, Color c) {
        g.setColor(c);
        g.fillRoundRect(x, y, w, h, r, r);
    }

    public static void drawRound(Graphics2D g, int x, int y, int w, int h, int r, Color c, float stroke) {
        g.setColor(c);
        g.setStroke(new BasicStroke(stroke));
        g.drawRoundRect(x, y, w, h, r, r);
    }
}

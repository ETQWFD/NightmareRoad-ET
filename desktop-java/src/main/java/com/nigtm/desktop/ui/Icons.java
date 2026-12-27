package com.nigtm.desktop.ui;

import java.awt.*;
import java.awt.geom.*;
import javax.swing.Icon;

/** 24x24 线性图标，风格与手机版矢量图标一致。 */
public final class Icons {
    public static final int HOME = 0, SPARK = 1, GALLERY = 2, GEAR = 3, SEARCH = 4,
            BACK = 5, CLOSE = 6, MIN = 7, DOWNLOAD = 8, CHECK = 9, FOLDER = 10,
            REFRESH = 11, TRASH = 12, PALETTE = 13, INFO = 14, STOP = 15, IMAGE = 16, MAX = 17, LOCK = 18,
            HISTORY = 19, IMPORT = 20, BELL = 21, EDIT = 22, LINK = 23;

    public static void paint(Graphics2D g, int icon, int x, int y, int size, Color c, float sw) {
        Graphics2D g2 = (Graphics2D) g.create();
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g2.translate(x, y);
        double s = size / 24.0;
        g2.scale(s, s);
        g2.setColor(c);
        g2.setStroke(new BasicStroke(sw, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        switch (icon) {
            case HOME -> {
                Path2D p = new Path2D.Double();
                p.moveTo(3, 10.5); p.lineTo(12, 3.5); p.lineTo(21, 10.5);
                g2.draw(p);
                g2.draw(new RoundRectangle2D.Double(5, 9.5, 14, 11, 3, 3));
                g2.draw(new Line2D.Double(10, 20.5, 10, 15)); g2.draw(new Line2D.Double(14, 20.5, 14, 15));
                g2.draw(new Line2D.Double(10, 15, 14, 15));
            }
            case SPARK -> {
                Path2D p = new Path2D.Double();
                p.moveTo(12, 2.5); p.curveTo(13.2, 8, 16, 10.8, 21.5, 12);
                p.curveTo(16, 13.2, 13.2, 16, 12, 21.5);
                p.curveTo(10.8, 16, 8, 13.2, 2.5, 12);
                p.curveTo(8, 10.8, 10.8, 8, 12, 2.5); p.closePath();
                g2.draw(p);
                g2.draw(new Line2D.Double(19, 3, 19, 6)); g2.draw(new Line2D.Double(17.5, 4.5, 20.5, 4.5));
            }
            case GALLERY -> {
                g2.draw(new RoundRectangle2D.Double(3, 4.5, 18, 15, 4, 4));
                g2.draw(new Ellipse2D.Double(7, 8, 3.2, 3.2));
                Path2D p = new Path2D.Double();
                p.moveTo(4, 17); p.lineTo(9.5, 12.2); p.lineTo(13, 15.2); p.lineTo(16, 12.6); p.lineTo(20.5, 17);
                g2.draw(p);
            }
            case GEAR -> {
                g2.draw(new Ellipse2D.Double(9, 9, 6, 6));
                for (int i = 0; i < 8; i++) {
                    double a = i * Math.PI / 4;
                    double x1 = 12 + Math.cos(a) * 6.4, y1 = 12 + Math.sin(a) * 6.4;
                    double x2 = 12 + Math.cos(a) * 9.2, y2 = 12 + Math.sin(a) * 9.2;
                    g2.draw(new Line2D.Double(x1, y1, x2, y2));
                }
            }
            case SEARCH -> {
                g2.draw(new Ellipse2D.Double(4.5, 4.5, 12, 12));
                g2.draw(new Line2D.Double(15.8, 15.8, 20.5, 20.5));
            }
            case BACK -> {
                Path2D p = new Path2D.Double();
                p.moveTo(14.5, 5); p.lineTo(7.5, 12); p.lineTo(14.5, 19);
                g2.draw(p);
            }
            case CLOSE -> {
                g2.draw(new Line2D.Double(5.5, 5.5, 18.5, 18.5));
                g2.draw(new Line2D.Double(18.5, 5.5, 5.5, 18.5));
            }
            case MIN -> g2.draw(new Line2D.Double(5, 12, 19, 12));
            case DOWNLOAD -> {
                g2.draw(new Line2D.Double(12, 3.5, 12, 15));
                Path2D p = new Path2D.Double();
                p.moveTo(7, 10.5); p.lineTo(12, 15.5); p.lineTo(17, 10.5); g2.draw(p);
                g2.draw(new Line2D.Double(4.5, 20, 19.5, 20));
            }
            case CHECK -> {
                Path2D p = new Path2D.Double();
                p.moveTo(4.5, 12.5); p.lineTo(9.5, 17.5); p.lineTo(19.5, 6.5); g2.draw(p);
            }
            case FOLDER -> {
                Path2D p = new Path2D.Double();
                p.moveTo(3, 7); p.lineTo(3, 19); p.lineTo(21, 19); p.lineTo(21, 8.5); p.lineTo(11, 8.5); p.lineTo(9, 5.5); p.lineTo(3, 5.5); p.closePath();
                g2.draw(p);
            }
            case REFRESH -> {
                g2.draw(new Arc2D.Double(4, 4, 16, 16, 40, 280, Arc2D.OPEN));
                Path2D p = new Path2D.Double();
                p.moveTo(18.5, 3.5); p.lineTo(19.2, 8.6); p.lineTo(14.2, 8.2); g2.draw(p);
            }
            case TRASH -> {
                g2.draw(new Line2D.Double(4.5, 6.5, 19.5, 6.5));
                g2.draw(new RoundRectangle2D.Double(6.5, 6.5, 11, 14, 2, 2));
                g2.draw(new Line2D.Double(9.5, 4, 14.5, 4));
                g2.draw(new Line2D.Double(10, 10.5, 10, 16.5)); g2.draw(new Line2D.Double(14, 10.5, 14, 16.5));
            }
            case PALETTE -> {
                g2.draw(new Ellipse2D.Double(3.5, 3.5, 17, 17));
                g2.fill(new Ellipse2D.Double(8, 7.5, 2.6, 2.6));
                g2.fill(new Ellipse2D.Double(13.6, 7.5, 2.6, 2.6));
                g2.fill(new Ellipse2D.Double(7, 12.6, 2.6, 2.6));
                g2.fill(new Ellipse2D.Double(13.8, 12.4, 2.6, 2.6));
            }
            case INFO -> {
                g2.draw(new Ellipse2D.Double(3.5, 3.5, 17, 17));
                g2.draw(new Line2D.Double(12, 10.5, 12, 16.5));
                g2.fill(new Ellipse2D.Double(10.9, 7, 2.2, 2.2));
            }
            case STOP -> {
                g2.draw(new RoundRectangle2D.Double(6, 6, 12, 12, 3, 3));
            }
            case MAX -> {
                g2.draw(new RoundRectangle2D.Double(4.5, 4.5, 15, 15, 3, 3));
                g2.draw(new Line2D.Double(9.5, 4.5, 9.5, 9.5));
                g2.draw(new Line2D.Double(9.5, 9.5, 4.5, 9.5));
            }
            case LOCK -> {
                g2.draw(new RoundRectangle2D.Double(5.5, 10.5, 13, 10, 2.5, 2.5));
                g2.draw(new Arc2D.Double(8, 4, 8, 11, 0, 180, Arc2D.OPEN));
                g2.fill(new Ellipse2D.Double(11, 14, 2, 3));
            }
            case IMAGE -> {
                g2.draw(new RoundRectangle2D.Double(3.5, 4.5, 17, 15, 3, 3));
                g2.draw(new Ellipse2D.Double(7, 8, 2.8, 2.8));
                Path2D p = new Path2D.Double();
                p.moveTo(4.5, 17); p.lineTo(10, 11.8); p.lineTo(14, 15.2); p.lineTo(20, 9.2); g2.draw(p);
            }
            case HISTORY -> {
                g2.draw(new Ellipse2D.Double(4, 4, 16, 16));
                g2.draw(new Line2D.Double(12, 7.5, 12, 12));
                g2.draw(new Line2D.Double(12, 12, 15.5, 14.2));
            }
            case IMPORT -> {
                g2.draw(new Line2D.Double(12, 15, 12, 3.5));
                Path2D p = new Path2D.Double();
                p.moveTo(7.5, 8); p.lineTo(12, 3.5); p.lineTo(16.5, 8); g2.draw(p);
                g2.draw(new RoundRectangle2D.Double(4, 13.5, 16, 7, 2, 2));
            }
            case BELL -> {
                Path2D p = new Path2D.Double();
                p.moveTo(5.5, 17); p.lineTo(6.5, 15.2); p.lineTo(6.5, 10.5);
                p.curveTo(6.5, 7.5, 8.5, 5.5, 12, 5.5); p.curveTo(15.5, 5.5, 17.5, 7.5, 17.5, 10.5);
                p.lineTo(17.5, 15.2); p.lineTo(18.5, 17); p.closePath(); g2.draw(p);
                g2.draw(new Arc2D.Double(9.5, 17, 5, 5, 180, 180, Arc2D.OPEN));
                g2.draw(new Line2D.Double(12, 3, 12, 5.5));
            }
            case EDIT -> {
                Path2D p = new Path2D.Double();
                p.moveTo(4, 20); p.lineTo(4.8, 15.8); p.lineTo(15.5, 5.1);
                p.lineTo(18.9, 8.5); p.lineTo(8.2, 19.2); p.closePath(); g2.draw(p);
                g2.draw(new Line2D.Double(13.5, 7.2, 16.8, 10.5));
            }
            case LINK -> {
                g2.draw(new Arc2D.Double(3, 8, 9, 8, 45, 180, Arc2D.OPEN));
                g2.draw(new Arc2D.Double(12, 8, 9, 8, 225, 180, Arc2D.OPEN));
                g2.draw(new Line2D.Double(8.5, 12.2, 15.5, 12.2));
            }
        }
        g2.dispose();
    }

    public static Icon icon(int which, int size, Color c) {
        return new Icon() {
            public void paintIcon(Component comp, Graphics g, int x, int y) {
                Graphics2D g2 = Theme.g2(g);
                paint(g2, which, x, y, size, c, 1.8f);
                g2.dispose();
            }
            public int getIconWidth() { return size; }
            public int getIconHeight() { return size; }
        };
    }
}

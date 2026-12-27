package com.nigtm.desktop.ui;

import com.nigtm.desktop.core.AppEnv;
import com.nigtm.desktop.core.Catalog;
import com.nigtm.desktop.core.SdEngine;

import javax.imageio.ImageIO;
import java.io.InputStream;

import javax.swing.*;
import java.awt.*;
import java.awt.event.*;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;

/** 无边框手机比例主窗口：顶部品牌条 + 页面 + 底部导航。 */
public class MainWindow extends JFrame {
    public final CardLayout cards = new CardLayout();
    public final JPanel content = new JPanel(cards);
    public final List<Page> pages = new ArrayList<>();
    public Catalog.Model currentModel;
    public GenerateScreen generateScreen;
    public HistoryScreen historyScreen;
    private static final String[] KEYS = {"home", "generate", "gallery", "history", "settings"};
    private static final String[] LABELS = {"模型", "生成", "社区", "历史", "设置"};
    private int selected = 0;
    private Rectangle restoreBounds;
    private boolean maximized;
    private final JPanel topBar;

    public MainWindow() {
        super("NIGTM");
        setUndecorated(true);
        setDefaultCloseOperation(EXIT_ON_CLOSE);
        setBackground(Theme.BG);
        JPanel root = new JPanel(new BorderLayout());
        root.setBackground(Theme.BG);
        root.setBorder(BorderFactory.createLineBorder(new Color(0x262A45), 1));

        topBar = buildTopBar();
        root.add(topBar, BorderLayout.NORTH);

        content.setOpaque(false);
        root.add(content, BorderLayout.CENTER);

        JPanel navWrap = new JPanel(new BorderLayout());
        navWrap.setOpaque(false);
        navWrap.setBorder(BorderFactory.createEmptyBorder(0, 10, 6, 10));
        navWrap.add(new Widgets.NavBar(0, LABELS, this::switchTo), BorderLayout.CENTER);
        root.add(navWrap, BorderLayout.SOUTH);

        setContentPane(root);
        try (InputStream in = MainWindow.class.getResourceAsStream("/assets/icon-256.png")) {
            if (in != null) setIconImage(ImageIO.read(in));
        } catch (Exception ignored) {}
        addWindowListener(new WindowAdapter() {
            public void windowClosing(WindowEvent e) { SdEngine.stop(); }
        });
        Dimension screen = Toolkit.getDefaultToolkit().getScreenSize();
        int w = Math.min(432, Math.max(400, screen.width - 60));
        int h = Math.min(900, Math.max(680, screen.height - 80));
        setSize(w, h);
        setMinimumSize(new Dimension(400, 680));
        setLocationRelativeTo(null);

        HomeScreen home = new HomeScreen(this);
        generateScreen = new GenerateScreen(this);
        GalleryScreen gallery = new GalleryScreen(this);
        historyScreen = new HistoryScreen(this);
        SettingsScreen settings = new SettingsScreen(this);
        addPage(home, "home");
        addPage(generateScreen, "generate");
        addPage(gallery, "gallery");
        addPage(historyScreen, "history");
        addPage(settings, "settings");
        switchTo(0);

        // 边缘拖动缩放
        ResizeAdapter ra = new ResizeAdapter();
        addMouseListener(ra);
        addMouseMotionListener(ra);
    }

    private JPanel buildTopBar() {
        JPanel bar = new JPanel(new BorderLayout()) {
            @Override protected void paintComponent(Graphics g) {
                Graphics2D g2 = Theme.g2(g);
                GradientPaint gp = new GradientPaint(0, 0, new Color(0x141733), getWidth(), 0, Theme.BG);
                g2.setPaint(gp);
                g2.fillRect(0, 0, getWidth(), getHeight());
                g2.setColor(new Color(0x242844));
                g2.fillRect(0, getHeight() - 1, getWidth(), 1);
                g2.dispose();
            }
        };
        bar.setOpaque(false);
        bar.setPreferredSize(new Dimension(10, 50));
        bar.setBorder(BorderFactory.createEmptyBorder(0, 16, 0, 8));

        JPanel left = UI.hbox();
        JComponent logo = new JComponent() {
            @Override protected void paintComponent(Graphics g) {
                Graphics2D g2 = Theme.g2(g);
                Theme.fillRound(g2, 0, 0, 26, 26, 9, Theme.PRIMARY);
                g2.setColor(Theme.ON_PRIMARY);
                g2.setFont(Theme.bold(15f));
                g2.drawString("N", 9, 19);
                g2.dispose();
            }
        };
        logo.setPreferredSize(new Dimension(26, 26));
        logo.setMaximumSize(new Dimension(26, 26));
        JLabel brand = UI.label("NIGTM", Theme.bold(15f), Theme.TEXT);
        JLabel tag = UI.label("本地 AI 绘画", Theme.regular(10.5f), Theme.MUTED);
        left.add(logo);
        left.add(Box.createHorizontalStrut(9));
        JPanel names = new JPanel();
        names.setOpaque(false);
        names.setLayout(new BoxLayout(names, BoxLayout.Y_AXIS));
        brand.setAlignmentX(Component.LEFT_ALIGNMENT);
        tag.setAlignmentX(Component.LEFT_ALIGNMENT);
        names.add(brand);
        names.add(tag);
        left.add(names);
        bar.add(left, BorderLayout.WEST);

        JPanel right = UI.hbox();
        right.add(winButton(Icons.MIN, () -> setState(Frame.ICONIFIED)));
        right.add(Box.createHorizontalStrut(2));
        right.add(winButton(Icons.MAX, this::toggleMax));
        right.add(Box.createHorizontalStrut(2));
        right.add(winButton(Icons.CLOSE, () -> System.exit(0)));
        bar.add(right, BorderLayout.EAST);

        MouseAdapter drag = new MouseAdapter() {
            Point start;
            public void mousePressed(MouseEvent e) { start = e.getPoint(); }
            public void mouseDragged(MouseEvent e) {
                if (maximized) return;
                Point p = e.getLocationOnScreen();
                setLocation(p.x - start.x, p.y - start.y);
            }
        };
        bar.addMouseListener(drag);
        bar.addMouseMotionListener(drag);
        return bar;
    }

    private JComponent winButton(int icon, Runnable action) {
        JComponent b = new JComponent() {
            boolean hover;
            {
                setPreferredSize(new Dimension(30, 30));
                setMaximumSize(new Dimension(30, 30));
                setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
                addMouseListener(new MouseAdapter() {
                    public void mouseEntered(MouseEvent e) { hover = true; repaint(); }
                    public void mouseExited(MouseEvent e) { hover = false; repaint(); }
                    public void mouseClicked(MouseEvent e) { action.run(); }
                });
            }
            @Override protected void paintComponent(Graphics g) {
                Graphics2D g2 = Theme.g2(g);
                if (hover) Theme.fillRound(g2, 2, 2, getWidth() - 4, getHeight() - 4, 9, new Color(255, 255, 255, 18));
                Icons.paint(g2, icon, getWidth() / 2 - 7, getHeight() / 2 - 7, 14, hover ? Theme.TEXT : Theme.MUTED, 1.6f);
                g2.dispose();
            }
        };
        return b;
    }

    private void toggleMax() {
        if (!maximized) {
            restoreBounds = getBounds();
            Rectangle r = GraphicsEnvironment.getLocalGraphicsEnvironment().getMaximumWindowBounds();
            setBounds(r);
            maximized = true;
        } else {
            setBounds(restoreBounds);
            maximized = false;
        }
        revalidate();
    }

    public void addPage(Page p, String key) {
        pages.add(p);
        content.add(p.root(), key);
    }

    public void switchTo(int index) {
        selected = index;
        cards.show(content, KEYS[index]);
        pages.get(index).onShow();
        // 重建导航选中态
        JPanel root = (JPanel) getContentPane();
        JPanel navWrap = (JPanel) root.getComponent(2);
        navWrap.removeAll();
        navWrap.add(new Widgets.NavBar(index, LABELS, this::switchTo), BorderLayout.CENTER);
        navWrap.revalidate();
        navWrap.repaint();
    }

    public void openGenerate(Catalog.Model model) {
        currentModel = model;
        generateScreen.setModel(model);
        switchTo(1);
    }

    /** 右下角拖拽缩放。 */
    private class ResizeAdapter extends MouseAdapter {
        Point start;
        boolean resizing;
        public void mouseMoved(MouseEvent e) {
            boolean corner = e.getX() > getWidth() - 18 && e.getY() > getHeight() - 18;
            setCursor(corner ? Cursor.getPredefinedCursor(Cursor.SE_RESIZE_CURSOR) : Cursor.getDefaultCursor());
        }
        public void mousePressed(MouseEvent e) {
            resizing = e.getX() > getWidth() - 18 && e.getY() > getHeight() - 18;
            start = e.getPoint();
        }
        public void mouseDragged(MouseEvent e) {
            if (!resizing) return;
            int w = Math.max(getMinimumSize().width, e.getX());
            int h = Math.max(getMinimumSize().height, e.getY());
            setSize(w, h);
            maximized = false;
        }
        public void mouseReleased(MouseEvent e) { resizing = false; }
    }

    public void shot() {
        try {
            Robot robot = new Robot();
            BufferedImage img = robot.createScreenCapture(getBounds());
            javax.imageio.ImageIO.write(img, "png", new java.io.File("shots/window.png"));
        } catch (Exception ignored) {}
    }
}

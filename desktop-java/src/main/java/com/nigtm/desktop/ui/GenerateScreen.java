package com.nigtm.desktop.ui;

import com.nigtm.desktop.core.*;

import javax.imageio.ImageIO;
import javax.swing.*;
import java.awt.*;
import java.awt.event.*;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.file.*;
import java.util.*;
import java.util.List;

/** 生成页：参数、真实引擎进度、实时预览与结果操作。 */
public class GenerateScreen implements Page {
    private final MainWindow win;
    private final JPanel root = new JPanel(new BorderLayout());
    private final JPanel body = UI.vbox();
    private PreviewPanel preview;
    private JLabel modelLabel, statusLabel;
    private UI.MTextArea prompt, negative;
    private final JTextField seedField = new JTextField();
    private final Map<String, JComponent> aspectChips = new LinkedHashMap<>();
    private final Map<String, JComponent> resChips = new LinkedHashMap<>();
    private final Map<String, JComponent> samplerChips = new LinkedHashMap<>();
    private final Map<Integer, JComponent> countChips = new LinkedHashMap<>();
    private final Widgets.MSlider steps = new Widgets.MSlider(4, 50, 24);
    private final Widgets.MSlider cfg = new Widgets.MSlider(1, 20, 7);
    private JLabel stepsVal, cfgVal;
    private Widgets.MButton generateBtn;
    private JPanel resultRow;
    private String aspect = "1:1";
    private int edge = 512;
    private String sampler = "dpm";
    private int count = 1;
    private Path lastOutput;
    private Catalog.Model model;
    private BufferedImage previewImage;
    private int progress = -1;

    public GenerateScreen(MainWindow win) {
        this.win = win;
        root.setOpaque(false);
        body.setOpaque(false);
        body.setBorder(BorderFactory.createEmptyBorder(14, 18, 14, 18));

        JPanel head = new JPanel(new BorderLayout());
        head.setOpaque(false);
        head.add(UI.title("生成"), BorderLayout.WEST);
        modelLabel = new JLabel("选择模型");
        modelLabel.setFont(Theme.medium(11f));
        modelLabel.setForeground(Theme.MUTED);
        modelLabel.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        modelLabel.addMouseListener(new MouseAdapter() { public void mouseClicked(MouseEvent e) { win.switchTo(0); } });
        head.add(modelLabel, BorderLayout.EAST);
        head.setMaximumSize(new Dimension(Integer.MAX_VALUE, 40));
        body.add(head);
        body.add(Box.createVerticalStrut(10));

        preview = new PreviewPanel();
        preview.setPreferredSize(new Dimension(10, 276));
        preview.setMaximumSize(new Dimension(Integer.MAX_VALUE, 280));
        body.add(preview);
        body.add(Box.createVerticalStrut(12));

        body.add(section("提示词"));
        prompt = new UI.MTextArea("描述你想画的画面，中英文均可…");
        prompt.setRows(3);
        prompt.setMaximumSize(new Dimension(Integer.MAX_VALUE, 76));
        body.add(prompt);
        body.add(Box.createVerticalStrut(8));

        body.add(section("负面提示词"));
        negative = new UI.MTextArea("不希望出现的内容…");
        negative.setRows(2);
        negative.setMaximumSize(new Dimension(Integer.MAX_VALUE, 56));
        body.add(negative);
        body.add(Box.createVerticalStrut(12));

        body.add(section("画幅"));
        JPanel aspectRow = new JPanel(new GridLayout(1, 5, 7, 0));
        aspectRow.setOpaque(false);
        aspectRow.setMaximumSize(new Dimension(Integer.MAX_VALUE, 32));
        for (String a : new String[]{"1:1", "3:4", "4:3", "9:16", "16:9"}) {
            JComponent c = optionChip(a, a.equals(aspect), () -> { aspect = a; repaintChips(aspectChips, aspect); });
            aspectChips.put(a, c);
            aspectRow.add(c);
        }
        body.add(aspectRow);
        body.add(Box.createVerticalStrut(10));

        body.add(section("清晰度"));
        JPanel resRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 7, 0));
        resRow.setOpaque(false);
        resRow.setMaximumSize(new Dimension(Integer.MAX_VALUE, 32));
        for (int s : new int[]{512, 640, 768}) {
            String key = String.valueOf(s);
            JComponent c = optionChip(s + " px", s == edge, () -> { edge = s; repaintChips(resChips, key); });
            c.setPreferredSize(new Dimension(76, 32));
            resChips.put(key, c);
            resRow.add(c);
        }
        body.add(resRow);
        body.add(Box.createVerticalStrut(10));

        body.add(section("采样器"));
        JPanel samplerBox = new JPanel(new GridLayout(2, 3, 7, 7));
        samplerBox.setOpaque(false);
        samplerBox.setMaximumSize(new Dimension(Integer.MAX_VALUE, 70));
        String[][] samplers = {{"dpm", "DPM++ 2M"}, {"dpm_sde", "DPM++ SDE"}, {"euler", "Euler"},
                {"euler_a", "Euler a"}, {"lcm", "LCM"}, {"dpm_karras", "DPM++ Karras"}};
        for (String[] s : samplers) {
            JComponent c = optionChip(s[1], s[0].equals(sampler), () -> { sampler = s[0]; repaintChips(samplerChips, s[0]); });
            samplerChips.put(s[0], c);
            samplerBox.add(c);
        }
        body.add(samplerBox);
        body.add(Box.createVerticalStrut(12));

        JPanel stepsRow = sliderRow("步数", steps, v -> stepsVal.setText(String.valueOf(v)));
        stepsVal = (JLabel) stepsRow.getClientProperty("value");
        body.add(stepsRow);
        body.add(Box.createVerticalStrut(4));
        JPanel cfgRow = sliderRow("CFG", cfg, v -> cfgVal.setText(String.valueOf(v)));
        cfgVal = (JLabel) cfgRow.getClientProperty("value");
        body.add(cfgRow);
        body.add(Box.createVerticalStrut(10));

        JPanel seedRow = UI.hbox();
        seedRow.setOpaque(false);
        seedRow.setMaximumSize(new Dimension(Integer.MAX_VALUE, 36));
        seedRow.add(UI.label("种子", Theme.medium(12f), Theme.MUTED));
        seedRow.add(Box.createHorizontalStrut(8));
        seedField.setOpaque(false);
        seedField.setBorder(BorderFactory.createEmptyBorder(8, 10, 8, 10));
        seedField.setFont(Theme.regular(12.5f));
        seedField.setForeground(Theme.TEXT);
        seedField.setCaretColor(Theme.PRIMARY);
        seedField.setToolTipText("留空随机");
        JPanel seedWrap = new JPanel(new BorderLayout()) {
            @Override protected void paintComponent(Graphics g) {
                Graphics2D g2 = Theme.g2(g);
                Theme.fillRound(g2, 0, 0, getWidth() - 1, getHeight() - 1, 12, Theme.CARD);
                Theme.drawRound(g2, 0, 0, getWidth() - 1, getHeight() - 1, 12, Theme.OUTLINE, 1f);
                g2.dispose();
            }
        };
        seedWrap.setOpaque(false);
        seedWrap.add(seedField);
        seedWrap.setPreferredSize(new Dimension(112, 32));
        seedWrap.setMaximumSize(new Dimension(112, 32));
        seedRow.add(seedWrap);
        seedRow.add(Box.createHorizontalStrut(5));
        seedRow.add(iconAction(Icons.REFRESH, () -> seedField.setText(String.valueOf(new Random().nextInt(1_000_000_000)))));
        seedRow.add(Box.createHorizontalStrut(14));
        seedRow.add(UI.label("数量", Theme.medium(12f), Theme.MUTED));
        seedRow.add(Box.createHorizontalStrut(6));
        for (int n = 1; n <= 4; n++) {
            JComponent c = countChip(n);
            countChips.put(n, c);
            seedRow.add(c);
            seedRow.add(Box.createHorizontalStrut(4));
        }
        seedRow.add(Box.createHorizontalGlue());
        body.add(seedRow);

        JPanel wrap = new JPanel(new BorderLayout());
        wrap.setOpaque(false);
        wrap.add(body, BorderLayout.NORTH);
        root.add(UI.scroll(wrap), BorderLayout.CENTER);

        // 固定底部操作区
        JPanel footer = new JPanel(new BorderLayout(0, 6)) {
            @Override protected void paintComponent(Graphics g) {
                Graphics2D g2 = Theme.g2(g);
                GradientPaint gp = new GradientPaint(0, 0, new Color(11, 12, 22, 190), 0, getHeight(), Theme.BG);
                g2.setPaint(gp);
                g2.fillRect(0, 0, getWidth(), getHeight());
                g2.setColor(new Color(0x222641));
                g2.fillRect(0, 0, getWidth(), 1);
                g2.dispose();
            }
        };
        footer.setOpaque(false);
        footer.setBorder(BorderFactory.createEmptyBorder(9, 18, 10, 18));

        JPanel infoRow = new JPanel(new BorderLayout());
        infoRow.setOpaque(false);
        statusLabel = UI.label("准备就绪", Theme.regular(11f), Theme.MUTED);
        infoRow.add(statusLabel, BorderLayout.WEST);
        resultRow = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        resultRow.setOpaque(false);
        Widgets.MButton save = new Widgets.MButton("保存图片", Widgets.MButton.Kind.GHOST);
        save.setFont(Theme.bold(11f));
        save.addActionListener(e -> saveAs());
        Widgets.MButton open = new Widgets.MButton("目录", Widgets.MButton.Kind.GHOST);
        open.setFont(Theme.bold(11f));
        open.addActionListener(e -> AppEnv.open(AppEnv.outputsDir));
        resultRow.add(save);
        resultRow.add(open);
        resultRow.setVisible(false);
        infoRow.add(resultRow, BorderLayout.EAST);
        footer.add(infoRow, BorderLayout.NORTH);

        generateBtn = new Widgets.MButton("开始生成", Widgets.MButton.Kind.PRIMARY);
        generateBtn.setFont(Theme.bold(14.5f));
        generateBtn.setPreferredSize(new Dimension(10, 44));
        generateBtn.addActionListener(e -> {
            if (SdEngine.isRunning()) {
                SdEngine.stop();
                statusLabel.setText("正在停止…");
            } else startGenerate();
        });
        footer.add(generateBtn, BorderLayout.CENTER);
        root.add(footer, BorderLayout.SOUTH);
        setModel(null);
    }

    private JPanel section(String text) {
        JPanel p = new JPanel(new BorderLayout());
        p.setOpaque(false);
        p.setMaximumSize(new Dimension(Integer.MAX_VALUE, 22));
        p.add(UI.label(text, Theme.bold(12f), Theme.MUTED), BorderLayout.WEST);
        p.setBorder(BorderFactory.createEmptyBorder(0, 1, 5, 0));
        return p;
    }

    private JComponent optionChip(String text, boolean selected, Runnable onClick) {
        JComponent c = new JComponent() {
            boolean hover;
            {
                setPreferredSize(new Dimension(10, 32));
                setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
                addMouseListener(new MouseAdapter() {
                    public void mouseEntered(MouseEvent e) { hover = true; repaint(); }
                    public void mouseExited(MouseEvent e) { hover = false; repaint(); }
                    public void mouseClicked(MouseEvent e) { onClick.run(); }
                });
            }
            @Override protected void paintComponent(Graphics g) {
                Graphics2D g2 = Theme.g2(g);
                boolean sel = Boolean.TRUE.equals(getClientProperty("sel"));
                Color bg = sel ? Theme.PRIMARY : (hover ? Theme.CARD_HI : Theme.CARD);
                Theme.fillRound(g2, 0, 0, getWidth(), getHeight(), 13, bg);
                if (!sel) Theme.drawRound(g2, 0, 0, getWidth() - 1, getHeight() - 1, 13, Theme.OUTLINE, 1f);
                g2.setFont(sel ? Theme.bold(11.5f) : Theme.medium(11.5f));
                g2.setColor(sel ? Theme.ON_PRIMARY : Theme.MUTED);
                FontMetrics fm = g2.getFontMetrics();
                g2.drawString(text, (getWidth() - fm.stringWidth(text)) / 2, (getHeight() - fm.getHeight()) / 2 + fm.getAscent());
                g2.dispose();
            }
        };
        c.putClientProperty("sel", selected);
        return c;
    }

    private void repaintChips(Map<String, JComponent> map, String key) {
        for (Map.Entry<String, JComponent> e : map.entrySet()) {
            e.getValue().putClientProperty("sel", e.getKey().equals(key));
            e.getValue().repaint();
        }
    }

    private JComponent countChip(int n) {
        return new JComponent() {
            {
                setPreferredSize(new Dimension(29, 30));
                setMaximumSize(new Dimension(29, 30));
                setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
                addMouseListener(new MouseAdapter() {
                    public void mouseClicked(MouseEvent e) { count = n; repaintCount(); }
                });
            }
            @Override protected void paintComponent(Graphics g) {
                Graphics2D g2 = Theme.g2(g);
                boolean sel = count == n;
                Theme.fillRound(g2, 0, 0, getWidth(), getHeight(), 15, sel ? Theme.PRIMARY : Theme.CARD);
                if (!sel) Theme.drawRound(g2, 0, 0, getWidth() - 1, getHeight() - 1, 15, Theme.OUTLINE, 1f);
                g2.setFont(Theme.bold(11.5f));
                g2.setColor(sel ? Theme.ON_PRIMARY : Theme.MUTED);
                FontMetrics fm = g2.getFontMetrics();
                String t = String.valueOf(n);
                g2.drawString(t, (getWidth() - fm.stringWidth(t)) / 2, (getHeight() - fm.getHeight()) / 2 + fm.getAscent());
                g2.dispose();
            }
        };
    }

    private void repaintCount() {
        for (Map.Entry<Integer, JComponent> e : countChips.entrySet()) e.getValue().repaint();
    }

    private JPanel sliderRow(String name, Widgets.MSlider slider, java.util.function.Consumer<Integer> onChange) {
        JPanel row = new JPanel(new BorderLayout(10, 0));
        row.setOpaque(false);
        row.setMaximumSize(new Dimension(Integer.MAX_VALUE, 30));
        JLabel n = UI.label(name, Theme.medium(12f), Theme.MUTED);
        n.setPreferredSize(new Dimension(36, 20));
        row.add(n, BorderLayout.WEST);
        JLabel val = UI.label(String.valueOf(slider.getValue()), Theme.bold(12.5f), Theme.TEXT);
        val.setPreferredSize(new Dimension(30, 20));
        val.setHorizontalAlignment(SwingConstants.RIGHT);
        row.add(val, BorderLayout.EAST);
        slider.setOnChange(onChange);
        row.add(slider, BorderLayout.CENTER);
        row.putClientProperty("value", val);
        return row;
    }

    private JComponent iconAction(int icon, Runnable action) {
        return new JComponent() {
            boolean hover;
            {
                setPreferredSize(new Dimension(32, 32));
                setMaximumSize(new Dimension(32, 32));
                setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
                addMouseListener(new MouseAdapter() {
                    public void mouseEntered(MouseEvent e) { hover = true; repaint(); }
                    public void mouseExited(MouseEvent e) { hover = false; repaint(); }
                    public void mouseClicked(MouseEvent e) { action.run(); }
                });
            }
            @Override protected void paintComponent(Graphics g) {
                Graphics2D g2 = Theme.g2(g);
                Theme.fillRound(g2, 0, 0, getWidth(), getHeight(), 11, hover ? Theme.CARD_HI : Theme.CARD);
                Icons.paint(g2, icon, getWidth() / 2 - 8, getHeight() / 2 - 8, 16, Theme.MUTED, 1.7f);
                g2.dispose();
            }
        };
    }

    public void setModel(Catalog.Model m) {
        model = m;
        if (m == null) { modelLabel.setText("选择模型"); return; }
        modelLabel.setText(m.name + " · " + (m.ready() ? "已就绪" : "未下载"));
        if (prompt != null && prompt.getText().isEmpty()) {
            prompt.setText(m.prompt == null ? "" : m.prompt);
            negative.setText(m.negative == null ? "" : m.negative);
        }
        preview.repaint();
    }

    private int[] dims() {
        String[] p = aspect.split(":");
        int rw = Integer.parseInt(p[0]), rh = Integer.parseInt(p[1]);
        int w, h;
        if (rw >= rh) { w = edge; h = edge * rh / rw; } else { h = edge; w = edge * rw / rh; }
        w = Math.max(128, Math.min(edge, (w + 32) / 64 * 64));
        h = Math.max(128, Math.min(edge, (h + 32) / 64 * 64));
        return new int[]{w, h};
    }

    private void startGenerate() {
        if (model == null) { win.switchTo(0); UI.toast(root, "请先选择一个模型"); return; }
        if (!model.ready()) { UI.toast(root, "模型尚未下载"); return; }
        String p = prompt.getText().trim();
        if (p.isEmpty()) { UI.toast(root, "请先输入提示词"); return; }
        SdEngine.Request r = new SdEngine.Request();
        r.model = model;
        r.prompt = p;
        r.negative = negative.getText().trim();
        r.sampler = sampler;
        r.steps = steps.getValue();
        r.cfg = cfg.getValue();
        int[] d = dims();
        r.width = d[0];
        r.height = d[1];
        r.count = count;
        r.threads = Math.max(1, Integer.parseInt(Prefs.get("threads", String.valueOf(Runtime.getRuntime().availableProcessors()))));
        try { r.seed = seedField.getText().isBlank() ? -1 : Integer.parseInt(seedField.getText().trim()); } catch (Exception e) { r.seed = -1; }

        progress = 0;
        previewImage = null;
        resultRow.setVisible(false);
        statusLabel.setForeground(Theme.MUTED);
        statusLabel.setText("引擎启动中…");
        generateBtn.setText("停止生成");
        generateBtn.repaint();
        preview.repaint();
        SdEngine.generate(r, new SdEngine.Listener() {
            public void onLog(String line) {
                if (progress > 0) return;
                SwingUtilities.invokeLater(() -> {
                    String t = line.length() > 56 ? line.substring(0, 56) + "…" : line;
                    if (!t.isBlank() && progress <= 0) statusLabel.setText(t);
                });
            }
            public void onProgress(int percent, Path pv) {
                progress = percent;
                if (pv != null && pv.toString().endsWith(".png")) {
                    try {
                        BufferedImage img = ImageIO.read(pv.toFile());
                        if (img != null) previewImage = img;
                    } catch (Exception ignored) {}
                }
                SwingUtilities.invokeLater(() -> { preview.repaint(); statusLabel.setText("生成中 " + Math.max(1, percent) + "%"); });
            }
            public void onFinish(List<Path> outputs) {
                SwingUtilities.invokeLater(() -> {
                    progress = 100;
                    if (!outputs.isEmpty()) {
                        lastOutput = outputs.get(0);
                        try { previewImage = ImageIO.read(lastOutput.toFile()); } catch (Exception ignored) {}
                    }
                    statusLabel.setForeground(Theme.GREEN);
                    statusLabel.setText("完成 · 已保存到输出目录");
                    generateBtn.setText("开始生成");
                    resultRow.setVisible(true);
                    preview.repaint();
                });
            }
            public void onError(String msg) {
                SwingUtilities.invokeLater(() -> {
                    progress = -1;
                    statusLabel.setForeground(Theme.RED);
                    statusLabel.setText("失败：" + msg);
                    generateBtn.setText("开始生成");
                    preview.repaint();
                });
            }
        });
    }

    private void saveAs() {
        if (lastOutput == null || !Files.exists(lastOutput)) return;
        JFileChooser fc = new JFileChooser();
        fc.setSelectedFile(new File("NIGTM-" + System.currentTimeMillis() + ".png"));
        if (fc.showSaveDialog(root) == JFileChooser.APPROVE_OPTION) {
            try {
                Files.copy(lastOutput, fc.getSelectedFile().toPath(), StandardCopyOption.REPLACE_EXISTING);
                UI.toast(root, "已保存");
            } catch (Exception e) { UI.toast(root, "保存失败"); }
        }
    }

    /** 自测入口：直接以当前模型开始一次生成。 */
    public void demoRun() { startGenerate(); }

    @Override public JComponent root() { return root; }

    @Override public void onShow() { if (model != null) setModel(model); }

    /** 预览区域。 */
    class PreviewPanel extends JComponent {
        PreviewPanel() {
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            addMouseListener(new MouseAdapter() {
                public void mouseClicked(MouseEvent e) {
                    if (previewImage != null) ImageViewer.show(root, previewImage, "预览");
                }
            });
        }
        @Override protected void paintComponent(Graphics g) {
            Graphics2D g2 = Theme.g2(g);
            int w = getWidth(), h = getHeight();
            Theme.fillRound(g2, 0, 0, w, h, Theme.RADIUS, new Color(0x0E1022));
            if (previewImage != null) {
                Shape clip = new RoundRectangle2D.Double(0, 0, w, h, Theme.RADIUS, Theme.RADIUS);
                Shape old = g2.getClip();
                g2.clip(clip);
                UI.drawContain(g2, previewImage, 6, 6, w - 12, h - 12);
                g2.setClip(old);
                Theme.drawRound(g2, 0, 0, w - 1, h - 1, Theme.RADIUS, new Color(0x2A2E4D), 1f);
            } else {
                Theme.drawRound(g2, 0, 0, w - 1, h - 1, Theme.RADIUS, new Color(0x262A45), 1f);
                Icons.paint(g2, Icons.IMAGE, w / 2 - 17, h / 2 - 40, 34, new Color(0x4A4F78), 1.6f);
                g2.setFont(Theme.medium(12.5f));
                g2.setColor(Theme.MUTED);
                String t = model == null ? "选择模型开始创作" : "输入提示词，点击开始生成";
                FontMetrics fm = g2.getFontMetrics();
                g2.drawString(t, (w - fm.stringWidth(t)) / 2, h / 2 + 14);
            }
            if (progress >= 0 && progress < 100) {
                int barW = w - 40;
                Theme.fillRound(g2, 20, h - 20, barW, 4, 2, new Color(0x33385C));
                Theme.fillRound(g2, 20, h - 20, (int) (barW * Math.max(0.02, progress / 100.0)), 4, 2, Theme.PRIMARY);
            }
            g2.dispose();
        }
    }
}

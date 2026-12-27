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

/** 生成页：文生图 / 图生图、LoRA、参数、真实引擎进度、预览与历史落盘。 */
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
    private final Map<String, JComponent> modeChips = new LinkedHashMap<>();
    private final Map<Integer, JComponent> countChips = new LinkedHashMap<>();
    private final Widgets.MSlider steps = new Widgets.MSlider(4, 50, 24);
    private final Widgets.MSlider cfg = new Widgets.MSlider(1, 20, 7);
    private final Widgets.MSlider strength = new Widgets.MSlider(20, 85, 60);
    private final Widgets.MSlider loraStrength = new Widgets.MSlider(10, 120, 80);
    private final Widgets.MSlider controlStrength = new Widgets.MSlider(10, 150, 90);
    private JLabel stepsVal, cfgVal, strengthVal, loraVal, loraLabel, initLabel, controlVal, controlSummary;
    private Widgets.MButton generateBtn;
    private JPanel resultRow, initSection;
    private JComponent initThumb;
    private String aspect = "1:1";
    private int edge = 512;
    private String sampler = "dpm";
    private int count = 1;
    private boolean img2img;
    private Path initImage, controlImage, controlNet;
    private BufferedImage initPreview;
    private String loraFile = "";
    private Path lastOutput;
    private Catalog.Model model;
    private BufferedImage previewImage;
    private int progress = -1;
    private volatile long activeSeed = -1;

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
        modelLabel.setForeground(Theme.PRIMARY);
        modelLabel.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        modelLabel.setToolTipText("点击切换已就绪模型");
        modelLabel.addMouseListener(new MouseAdapter() { public void mouseClicked(MouseEvent e) { chooseModel(); } });
        head.add(modelLabel, BorderLayout.EAST);
        head.setMaximumSize(new Dimension(Integer.MAX_VALUE, 40));
        body.add(head);
        body.add(Box.createVerticalStrut(9));

        // 顶层模式：与手机版一致的「文生图 / 图生图（修图）」入口
        JPanel modeRow = new JPanel(new GridLayout(1, 2, 8, 0));
        modeRow.setOpaque(false);
        modeRow.setMaximumSize(new Dimension(Integer.MAX_VALUE, 34));
        for (String m : new String[]{"txt2img", "img2img"}) {
            JComponent c = optionChip(m.equals("txt2img") ? "文生图" : "图生图 · 修图", m.equals("txt2img"), () -> {
                img2img = m.equals("img2img");
                repaintChips(modeChips, m);
                initSection.setVisible(img2img);
                body.revalidate(); body.repaint();
                preview.repaint();
            });
            modeChips.put(m, c);
            modeRow.add(c);
        }
        body.add(modeRow);
        body.add(Box.createVerticalStrut(10));

        preview = new PreviewPanel();
        preview.setPreferredSize(new Dimension(10, 248));
        preview.setMaximumSize(new Dimension(Integer.MAX_VALUE, 252));
        body.add(preview);
        body.add(Box.createVerticalStrut(10));

        initSection = UI.vbox();
        initSection.setOpaque(false);
        JPanel initRow = new JPanel(new BorderLayout(8, 0));
        initRow.setOpaque(false);
        initRow.setMaximumSize(new Dimension(Integer.MAX_VALUE, 62));
        initThumb = new JComponent() {
            {
                setPreferredSize(new Dimension(64, 60));
                setMaximumSize(new Dimension(64, 60));
                setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
                addMouseListener(new MouseAdapter() { public void mouseClicked(MouseEvent e) { chooseInitImage(); } });
            }
            @Override protected void paintComponent(Graphics g) {
                Graphics2D g2 = Theme.g2(g);
                Theme.fillRound(g2, 0, 0, getWidth(), getHeight(), 12, Theme.CARD);
                if (initPreview != null) UI.drawCover(g2, initPreview, 0, 0, getWidth(), getHeight(), 12);
                else Icons.paint(g2, Icons.IMPORT, getWidth() / 2 - 10, getHeight() / 2 - 10, 20, Theme.MUTED, 1.7f);
                g2.dispose();
            }
        };
        initRow.add(initThumb, BorderLayout.WEST);
        JPanel initRight = UI.vbox();
        initLabel = UI.label("选择一张图片作为底图", Theme.medium(11.5f), Theme.TEXT);
        initRight.add(initLabel);
        initRight.add(Box.createVerticalStrut(2));
        initRight.add(UI.label("sd-cli 会按重绘强度保留原图结构", Theme.regular(10f), Theme.MUTED));
        initRight.add(Box.createVerticalStrut(5));
        JPanel initBtns = UI.hbox();
        Widgets.MButton pick = new Widgets.MButton("选择图片", Widgets.MButton.Kind.TONAL);
        pick.setFont(Theme.bold(10.5f));
        pick.setBorder(BorderFactory.createEmptyBorder(5, 10, 5, 10));
        pick.addActionListener(e -> chooseInitImage());
        Widgets.MButton clear = new Widgets.MButton("清除", Widgets.MButton.Kind.GHOST);
        clear.setFont(Theme.bold(10.5f));
        clear.setBorder(BorderFactory.createEmptyBorder(5, 10, 5, 10));
        clear.addActionListener(e -> { initImage = null; initPreview = null; initLabel.setText("选择一张图片作为底图"); initThumb.repaint(); preview.repaint(); });
        initBtns.add(pick); initBtns.add(Box.createHorizontalStrut(6)); initBtns.add(clear); initBtns.add(Box.createHorizontalGlue());
        initRight.add(initBtns);
        initRow.add(initRight, BorderLayout.CENTER);
        initSection.add(initRow);
        initSection.add(Box.createVerticalStrut(4));
        JPanel strengthRow = sliderRow("重绘", strength, v -> strengthVal.setText(String.format(Locale.ROOT, "%.2f", v / 100.0)));
        strengthVal = (JLabel) strengthRow.getClientProperty("value");
        strengthVal.setText(String.format(Locale.ROOT, "%.2f", strength.getValue() / 100.0));
        initSection.add(strengthRow);
        initSection.add(Box.createVerticalStrut(8));
        initSection.setVisible(false);
        body.add(initSection);

        body.add(section("提示词"));
        prompt = new UI.MTextArea("描述你想画的画面，中英文均可…");
        prompt.setRows(3);
        prompt.setMaximumSize(new Dimension(Integer.MAX_VALUE, 74));
        body.add(prompt);
        body.add(Box.createVerticalStrut(7));

        body.add(section("负面提示词"));
        negative = new UI.MTextArea("不希望出现的内容…");
        negative.setRows(2);
        negative.setMaximumSize(new Dimension(Integer.MAX_VALUE, 52));
        body.add(negative);
        body.add(Box.createVerticalStrut(10));

        // LoRA：真实通过 --lora-model-dir + <lora:name:weight> 传给 sd-cli
        body.add(section("LoRA（可选）"));
        JPanel loraRow = new JPanel(new BorderLayout(8, 0));
        loraRow.setOpaque(false);
        loraRow.setMaximumSize(new Dimension(Integer.MAX_VALUE, 36));
        loraLabel = UI.label("不使用 LoRA", Theme.medium(12f), Theme.TEXT);
        loraLabel.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        loraLabel.setToolTipText("点击选择已导入 LoRA 或导入新的 LoRA 文件");
        loraLabel.addMouseListener(new MouseAdapter() { public void mouseClicked(MouseEvent e) { chooseLora(); } });
        JPanel loraWrap = new JPanel(new BorderLayout()) {
            @Override protected void paintComponent(Graphics g) {
                Graphics2D g2 = Theme.g2(g);
                Theme.fillRound(g2, 0, 0, getWidth() - 1, getHeight() - 1, 12, Theme.CARD);
                Theme.drawRound(g2, 0, 0, getWidth() - 1, getHeight() - 1, 12, Theme.OUTLINE, 1f);
                g2.dispose();
            }
        };
        loraWrap.setOpaque(false);
        loraWrap.setBorder(BorderFactory.createEmptyBorder(8, 12, 8, 12));
        loraWrap.add(loraLabel, BorderLayout.CENTER);
        loraWrap.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        loraWrap.addMouseListener(new MouseAdapter() { public void mouseClicked(MouseEvent e) { chooseLora(); } });
        loraRow.add(loraWrap, BorderLayout.CENTER);
        JComponent loraClear = iconAction(Icons.CLOSE, () -> setLora(""));
        loraRow.add(loraClear, BorderLayout.EAST);
        body.add(loraRow);
        body.add(Box.createVerticalStrut(4));
        JPanel loraSliderRow = sliderRow("权重", loraStrength, v -> loraVal.setText(String.format(Locale.ROOT, "%.2f", v / 100.0)));
        loraVal = (JLabel) loraSliderRow.getClientProperty("value");
        loraVal.setText(String.format(Locale.ROOT, "%.2f", loraStrength.getValue() / 100.0));
        body.add(loraSliderRow);
        body.add(Box.createVerticalStrut(8));

        // ControlNet：官方 sd-cli 支持 --control-net / --control-image / --control-strength
        body.add(section("ControlNet（可选）"));
        JPanel cnBtns = new JPanel(new GridLayout(1, 2, 7, 0));
        cnBtns.setOpaque(false);
        cnBtns.setMaximumSize(new Dimension(Integer.MAX_VALUE, 32));
        Widgets.MButton pickControlImage = new Widgets.MButton("选择控制图", Widgets.MButton.Kind.TONAL);
        pickControlImage.setFont(Theme.bold(11f));
        pickControlImage.addActionListener(e -> chooseControlImage());
        Widgets.MButton pickControlNet = new Widgets.MButton("选择 ControlNet 模型", Widgets.MButton.Kind.TONAL);
        pickControlNet.setFont(Theme.bold(11f));
        pickControlNet.addActionListener(e -> chooseControlNet());
        cnBtns.add(pickControlImage); cnBtns.add(pickControlNet);
        body.add(cnBtns);
        controlSummary = UI.label("未选择 · 控制图与 ControlNet 模型需成对使用", Theme.regular(10.5f), Theme.MUTED);
        controlSummary.setBorder(BorderFactory.createEmptyBorder(5, 2, 0, 2));
        controlSummary.setAlignmentX(Component.LEFT_ALIGNMENT);
        body.add(controlSummary);
        body.add(Box.createVerticalStrut(4));
        JPanel cnSliderRow = sliderRow("控制", controlStrength,
                v -> controlVal.setText(String.format(Locale.ROOT, "%.2f", v / 100.0)));
        controlVal = (JLabel) cnSliderRow.getClientProperty("value");
        controlVal.setText(String.format(Locale.ROOT, "%.2f", controlStrength.getValue() / 100.0));
        body.add(cnSliderRow);
        body.add(Box.createVerticalStrut(8));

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
        body.add(Box.createVerticalStrut(9));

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
        body.add(Box.createVerticalStrut(9));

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
        body.add(Box.createVerticalStrut(10));

        JPanel stepsRow = sliderRow("步数", steps, v -> stepsVal.setText(String.valueOf(v)));
        stepsVal = (JLabel) stepsRow.getClientProperty("value");
        body.add(stepsRow);
        body.add(Box.createVerticalStrut(3));
        JPanel cfgRow = sliderRow("CFG", cfg, v -> cfgVal.setText(String.valueOf(v)));
        cfgVal = (JLabel) cfgRow.getClientProperty("value");
        body.add(cfgRow);
        body.add(Box.createVerticalStrut(8));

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
        seedWrap.setPreferredSize(new Dimension(100, 32));
        seedWrap.setMaximumSize(new Dimension(100, 32));
        seedRow.add(seedWrap);
        seedRow.add(Box.createHorizontalStrut(5));
        seedRow.add(iconAction(Icons.REFRESH, () -> seedField.setText(String.valueOf(new Random().nextInt(1_000_000_000)))));
        seedRow.add(Box.createHorizontalStrut(10));
        seedRow.add(UI.label("数量", Theme.medium(12f), Theme.MUTED));
        seedRow.add(Box.createHorizontalStrut(5));
        for (int n = 1; n <= 4; n++) {
            JComponent c = countChip(n);
            countChips.put(n, c);
            seedRow.add(c);
            seedRow.add(Box.createHorizontalStrut(3));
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
                String t = getText == null ? text : getText;
                g2.drawString(t, (getWidth() - fm.stringWidth(t)) / 2, (getHeight() - fm.getHeight()) / 2 + fm.getAscent());
                g2.dispose();
            }
            String getText;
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
                setPreferredSize(new Dimension(26, 30));
                setMaximumSize(new Dimension(26, 30));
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
        val.setPreferredSize(new Dimension(36, 20));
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
        modelLabel.setText(m.title() + " · " + (m.ready() ? "已就绪" : "未下载"));
        if (prompt != null && prompt.getText().isEmpty()) {
            prompt.setText(m.prompt == null ? "" : m.prompt);
            negative.setText(m.negative == null ? "" : m.negative);
        }
        preview.repaint();
    }

    public Catalog.Model currentModel() { return model; }

    private void chooseModel() {
        List<Catalog.Model> ready = Catalog.readyModels();
        if (ready.isEmpty()) {
            win.switchTo(0);
            UI.toast(root, "还没有已下载模型，请先在模型页下载或导入");
            return;
        }
        JPopupMenu menu = new JPopupMenu();
        menu.setBackground(Theme.CARD);
        for (Catalog.Model m : ready) {
            JMenuItem it = new JMenuItem(m.title() + (m.ready() ? "  ·  已就绪" : "  ·  未下载"));
            it.setFont(Theme.medium(12f));
            it.addActionListener(e -> setModel(m));
            menu.add(it);
        }
        menu.addSeparator();
        JMenuItem go = new JMenuItem("去模型页选择 / 下载…");
        go.addActionListener(e -> win.switchTo(0));
        menu.add(go);
        menu.show(modelLabel, 0, modelLabel.getHeight());
    }

    private void chooseInitImage() {
        JFileChooser fc = new JFileChooser();
        fc.setDialogTitle("选择图生图底图");
        fc.setFileFilter(new javax.swing.filechooser.FileNameExtensionFilter("图片 (PNG/JPG/WEBP/BMP)", "png", "jpg", "jpeg", "webp", "bmp"));
        if (fc.showOpenDialog(root) != JFileChooser.APPROVE_OPTION) return;
        try {
            BufferedImage img = ImageIO.read(fc.getSelectedFile());
            if (img == null) { UI.toast(root, "无法读取这张图片，请换 PNG/JPG"); return; }
            initImage = fc.getSelectedFile().toPath();
            initPreview = img;
            initLabel.setText(initImage.getFileName() + " · " + img.getWidth() + "×" + img.getHeight());
            // 按底图比例自动匹配画幅，减少变形
            double r = img.getWidth() / (double) Math.max(1, img.getHeight());
            String best = "1:1"; double bestD = 9;
            for (String a : new String[]{"1:1", "3:4", "4:3", "9:16", "16:9"}) {
                String[] p = a.split(":");
                double d = Math.abs(r - Integer.parseInt(p[0]) / (double) Integer.parseInt(p[1]));
                if (d < bestD) { bestD = d; best = a; }
            }
            aspect = best; repaintChips(aspectChips, best);
            initThumb.repaint(); preview.repaint();
        } catch (Exception ex) { UI.toast(root, "读取图片失败：" + ex.getMessage()); }
    }

    private void chooseControlImage() {
        JFileChooser fc = new JFileChooser();
        fc.setDialogTitle("选择 ControlNet 控制图（线稿 / 姿态 / 深度参考图）");
        fc.setFileFilter(new javax.swing.filechooser.FileNameExtensionFilter("图片 (PNG/JPG/WEBP/BMP)", "png", "jpg", "jpeg", "webp", "bmp"));
        if (fc.showOpenDialog(root) != JFileChooser.APPROVE_OPTION) return;
        setControlImage(fc.getSelectedFile().toPath());
    }

    private void setControlImage(Path path) {
        controlImage = path;
        refreshControlSummary();
        if (path != null && controlNet == null) UI.toast(root, "已选控制图，还需选择 ControlNet 模型");
    }

    private void chooseControlNet() {
        JFileChooser fc = new JFileChooser();
        fc.setDialogTitle("选择 ControlNet 模型（.safetensors / .ckpt / .gguf）");
        fc.setFileFilter(new javax.swing.filechooser.FileNameExtensionFilter("ControlNet 模型", "safetensors", "ckpt", "gguf"));
        if (fc.showOpenDialog(root) != JFileChooser.APPROVE_OPTION) return;
        setControlNet(fc.getSelectedFile().toPath());
    }

    private void setControlNet(Path path) {
        controlNet = path;
        refreshControlSummary();
        if (path != null && controlImage == null) UI.toast(root, "已选 ControlNet 模型，还需选择控制图");
    }

    private void refreshControlSummary() {
        if (controlSummary == null) return;
        if (controlImage == null && controlNet == null) {
            controlSummary.setText("未选择 · 控制图与 ControlNet 模型需成对使用");
            controlSummary.setForeground(Theme.MUTED);
        } else {
            String ci = controlImage == null ? "未选控制图" : controlImage.getFileName().toString();
            String cn = controlNet == null ? "未选模型" : controlNet.getFileName().toString();
            controlSummary.setText(ci + "  +  " + cn);
            controlSummary.setForeground(controlImage != null && controlNet != null ? Theme.GREEN : Theme.GOLD);
        }
        controlSummary.repaint();
    }

    private void setLora(String file) {
        loraFile = file == null ? "" : file;
        if (loraFile.isBlank()) {
            loraLabel.setText("不使用 LoRA");
            loraLabel.setForeground(Theme.TEXT);
        } else {
            loraLabel.setText(Catalog.stripExt(Path.of(loraFile).getFileName().toString()));
            loraLabel.setForeground(Theme.PRIMARY);
        }
        root.repaint();
    }

    private void chooseLora() {
        Catalog.scanLoras();
        JPopupMenu menu = new JPopupMenu();
        menu.setBackground(Theme.CARD);
        JMenuItem none = new JMenuItem("不使用 LoRA");
        none.addActionListener(e -> setLora(""));
        menu.add(none);
        if (!Catalog.loras.isEmpty()) menu.addSeparator();
        for (Catalog.Lora l : Catalog.loras) {
            JMenuItem it = new JMenuItem(l.name + "  ·  " + l.sizeText());
            it.addActionListener(e -> setLora(l.fileName));
            menu.add(it);
        }
        menu.addSeparator();
        JMenuItem imp = new JMenuItem("导入 LoRA 文件…");
        imp.addActionListener(e -> importLoraFromChooser());
        menu.add(imp);
        menu.show(loraLabel, 0, loraLabel.getHeight());
    }

    private void importLoraFromChooser() {
        JFileChooser fc = new JFileChooser();
        fc.setDialogTitle("选择 LoRA 文件");
        fc.setFileFilter(new javax.swing.filechooser.FileNameExtensionFilter("LoRA (.safetensors/.pt/.ckpt)", "safetensors", "pt", "ckpt"));
        if (fc.showOpenDialog(root) != JFileChooser.APPROVE_OPTION) return;
        try {
            Catalog.Lora l = Catalog.importLora(fc.getSelectedFile().toPath());
            setLora(l.fileName);
            UI.toast(root, "LoRA 已导入：" + l.name);
        } catch (Exception ex) { UI.toast(root, "导入失败：" + ex.getMessage()); }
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
        if (SdEngine.isRunning()) return;
        if (model == null) { win.switchTo(0); UI.toast(root, "请先选择一个模型"); return; }
        if (!model.ready()) { UI.toast(root, "模型尚未下载"); win.switchTo(0); return; }
        String p = prompt.getText().trim();
        if (p.isEmpty()) { UI.toast(root, "请先输入提示词"); return; }
        if (img2img && (initImage == null || !Files.isRegularFile(initImage))) {
            UI.toast(root, "图生图请先选择一张底图"); return;
        }
        if (Catalog.loras.stream().noneMatch(l -> l.fileName.equals(loraFile))) loraFile = "";
        if ((controlImage != null) != (controlNet != null)) {
            UI.toast(root, "ControlNet 需要同时选择控制图和模型（或都清除）"); return;
        }
        if (controlImage != null && (!Files.isRegularFile(controlImage) || !Files.isRegularFile(controlNet))) {
            UI.toast(root, "ControlNet 文件不存在，请重新选择"); return;
        }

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
        if (img2img) {
            r.initImage = initImage;
            r.strength = strength.getValue() / 100.0;
        }
        if (!loraFile.isBlank()) {
            r.lora = loraFile;
            r.loraWeight = loraStrength.getValue() / 100.0;
        }
        if (controlImage != null && controlNet != null) {
            r.controlImage = controlImage;
            r.controlNet = controlNet;
            r.controlStrength = controlStrength.getValue() / 100.0;
        }

        final String usedPrompt = p, usedNegative = r.negative, usedSampler = sampler, usedMode = img2img ? "img2img" : "txt2img";
        final String usedLora = r.lora == null ? "" : r.lora;
        final double usedLoraWeight = r.loraWeight, usedStrength = r.strength, usedCfg = r.cfg;
        final String usedControlImage = r.controlImage == null ? "" : r.controlImage.toString();
        final String usedControlNet = r.controlNet == null ? "" : r.controlNet.toString();
        final double usedControlStrength = r.controlStrength;
        final int usedSteps = r.steps, usedW = r.width, usedH = r.height, usedCount = r.count;
        final Catalog.Model usedModel = model;
        activeSeed = r.seed > 0 ? r.seed : -1;
        progress = 0;
        previewImage = img2img ? initPreview : null;
        resultRow.setVisible(false);
        statusLabel.setForeground(Theme.MUTED);
        statusLabel.setText("引擎启动中…");
        generateBtn.setText("停止生成");
        generateBtn.repaint();
        preview.repaint();
        SdEngine.generate(r, new SdEngine.Listener() {
            public void onSeed(long seed) { activeSeed = seed; }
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
                SwingUtilities.invokeLater(() -> {
                    preview.repaint();
                    statusLabel.setText(percent >= 94 ? "正在解码输出图像…" : "生成中 " + Math.max(1, percent) + "%");
                });
            }
            public void onFinish(List<Path> outputs) {
                SwingUtilities.invokeLater(() -> {
                    progress = 100;
                    if (!outputs.isEmpty()) {
                        lastOutput = outputs.get(0);
                        try { previewImage = ImageIO.read(lastOutput.toFile()); } catch (Exception ignored) {}
                    }
                    long seed0 = activeSeed;
                    for (int i = 0; i < outputs.size(); i++) {
                        HistoryStore.Entry e = new HistoryStore.Entry();
                        e.file = outputs.get(i).toString();
                        e.prompt = usedPrompt;
                        e.negative = usedNegative;
                        e.model = usedModel.id;
                        e.modelName = usedModel.title();
                        e.mode = usedMode;
                        e.sampler = usedSampler;
                        e.lora = usedLora;
                        e.loraWeight = usedLoraWeight;
                        e.strength = usedStrength;
                        e.controlImage = usedControlImage;
                        e.controlNet = usedControlNet;
                        e.controlStrength = usedControlStrength;
                        e.steps = usedSteps;
                        e.cfg = usedCfg;
                        e.width = usedW;
                        e.height = usedH;
                        e.seed = seed0 > 0 ? (int) (seed0 + i) : -1;
                        e.ts = System.currentTimeMillis();
                        HistoryStore.append(e);
                    }
                    if (win.historyScreen != null) win.historyScreen.reload();
                    statusLabel.setForeground(Theme.GREEN);
                    statusLabel.setText("完成 · 已保存到输出目录");
                    generateBtn.setText("开始生成");
                    resultRow.setVisible(true);
                    preview.repaint();
                    UI.toast(root, "生成完成，已记录到历史");
                });
            }
            public void onError(String msg) {
                SwingUtilities.invokeLater(() -> {
                    progress = -1;
                    statusLabel.setForeground(Theme.RED);
                    statusLabel.setText(msg != null && msg.contains("已停止") ? "已停止" : "失败：" + msg);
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

    /** 从历史记录恢复完整参数。 */
    public void applyHistory(HistoryStore.Entry e) {
        if (e == null) return;
        Catalog.Model m = Catalog.byId(e.model);
        if (m == null) m = Catalog.findByFile(Path.of(e.model == null ? "" : e.model).getFileName().toString());
        setModel(m != null && m.ready() ? m : model);
        prompt.setText(e.prompt == null ? "" : e.prompt);
        negative.setText(e.negative == null ? "" : e.negative);
        steps.setValue(e.steps > 0 ? e.steps : 20); stepsVal.setText(String.valueOf(steps.getValue()));
        cfg.setValue((int) Math.round(e.cfg > 0 ? e.cfg : 7)); cfgVal.setText(String.valueOf(cfg.getValue()));
        int ed = Math.max(e.width, e.height);
        int pickEdge = 512;
        for (int s : new int[]{512, 640, 768}) if (Math.abs(s - ed) <= Math.abs(pickEdge - ed)) pickEdge = s;
        edge = pickEdge; repaintChips(resChips, String.valueOf(edge));
        String ratio = "1:1";
        if (e.width > 0 && e.height > 0) {
            double r = e.width / (double) e.height;
            double bestD = 9;
            for (String a : new String[]{"1:1", "3:4", "4:3", "9:16", "16:9"}) {
                String[] p = a.split(":");
                double d = Math.abs(r - Integer.parseInt(p[0]) / (double) Integer.parseInt(p[1]));
                if (d < bestD) { bestD = d; ratio = a; }
            }
        }
        aspect = ratio; repaintChips(aspectChips, aspect);
        sampler = e.sampler == null ? "dpm" : e.sampler;
        repaintChips(samplerChips, sampler);
        if (e.seed > 0) seedField.setText(String.valueOf(e.seed)); else seedField.setText("");
        count = 1; repaintCount();
        if (e.lora != null && !e.lora.isBlank() && Files.isRegularFile(AppEnv.lorasDir.resolve(e.lora))) {
            setLora(e.lora);
            int lw = (int) Math.round((e.loraWeight > 0 ? e.loraWeight : 0.8) * 100);
            loraStrength.setValue(lw); loraVal.setText(String.format(Locale.ROOT, "%.2f", loraStrength.getValue() / 100.0));
        }
        boolean canInit = e.path() != null && Files.isRegularFile(e.path()) && "img2img".equals(e.mode);
        if (canInit) {
            try {
                initPreview = ImageIO.read(e.path().toFile());
                initImage = e.path();
                initLabel.setText(initImage.getFileName() + " · 来自历史输出");
            } catch (Exception ignored) {}
        }
        try {
            controlImage = e.controlImage == null || e.controlImage.isBlank() ? null : Path.of(e.controlImage);
            controlNet = e.controlNet == null || e.controlNet.isBlank() ? null : Path.of(e.controlNet);
            if (controlImage != null && !Files.isRegularFile(controlImage)) controlImage = null;
            if (controlNet != null && !Files.isRegularFile(controlNet)) controlNet = null;
            if ((controlImage == null) != (controlNet == null)) { controlImage = null; controlNet = null; }
        } catch (Exception ex) { controlImage = null; controlNet = null; }
        controlStrength.setValue((int) Math.round((e.controlStrength > 0 ? e.controlStrength : 0.9) * 100));
        controlVal.setText(String.format(Locale.ROOT, "%.2f", controlStrength.getValue() / 100.0));
        refreshControlSummary();
        img2img = canInit;
        repaintChips(modeChips, img2img ? "img2img" : "txt2img");
        initSection.setVisible(img2img);
        int st = (int) Math.round((e.strength > 0 ? e.strength : 0.6) * 100);
        strength.setValue(st); strengthVal.setText(String.format(Locale.ROOT, "%.2f", strength.getValue() / 100.0));
        body.revalidate(); body.repaint(); preview.repaint();
    }

    /** 自测入口：直接以当前模型开始一次生成。 */
    public void demoRun() { startGenerate(); }

    public void setImg2ImgDemo(Path image) {
        img2img = true;
        repaintChips(modeChips, "img2img");
        initImage = image;
        try { initPreview = ImageIO.read(image.toFile()); } catch (Exception ignored) {}
        if (initPreview != null) initLabel.setText(initImage.getFileName() + " · " + initPreview.getWidth() + "×" + initPreview.getHeight());
        initSection.setVisible(true);
        body.revalidate(); preview.repaint();
    }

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
                String t = model == null ? "选择模型开始创作"
                        : img2img ? "选择底图并输入修图提示词，点击开始生成" : "输入提示词，点击开始生成";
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
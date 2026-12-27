package com.nigtm.desktop.ui;

import com.nigtm.desktop.core.AppEnv;
import com.nigtm.desktop.core.Catalog;
import com.nigtm.desktop.core.Downloader;
import com.nigtm.desktop.core.Prefs;
import com.nigtm.desktop.core.RemoteExtras;

import javax.swing.*;
import java.awt.*;
import java.awt.event.*;
import java.awt.geom.RoundRectangle2D;
import java.io.File;
import java.nio.file.*;
import java.util.*;
import java.util.List;

/** 模型页：CPU / NPU 分栏、搜索、下载与“使用”。 */
public class HomeScreen implements Page {
    private final MainWindow win;
    private final JPanel root = new JPanel(new BorderLayout());
    private final JPanel list = UI.vbox();
    private final List<ModelCard> cards = new ArrayList<>();
    private final JTextField search = new Widgets.HintField("搜索模型（中文 / 英文 / 型号）…");
    private final JLabel countLabel;
    private final JLabel subtitleLabel;
    private int tab = 0;
    private JComponent tabCpu, tabNpu;

    public HomeScreen(MainWindow win) {
        this.win = win;
        root.setOpaque(false);
        root.setBorder(BorderFactory.createEmptyBorder(14, 18, 0, 16));

        JPanel head = UI.vbox();
        head.setOpaque(false);
        JPanel titleRow = new JPanel(new BorderLayout());
        titleRow.setOpaque(false);
        titleRow.add(UI.title("模型"), BorderLayout.WEST);
        countLabel = UI.label("", Theme.medium(11f), Theme.MUTED);
        titleRow.add(countLabel, BorderLayout.EAST);
        head.add(titleRow);
        head.add(Box.createVerticalStrut(3));
        subtitleLabel = UI.sub("CPU 本地推理 · 正在读取模型目录");
        head.add(subtitleLabel);
        head.add(Box.createVerticalStrut(11));

        // 搜索框
        JPanel searchBox = new JPanel(new BorderLayout(8, 0)) {
            @Override protected void paintComponent(Graphics g) {
                Graphics2D g2 = Theme.g2(g);
                Theme.fillRound(g2, 0, 0, getWidth() - 1, getHeight() - 1, 14, Theme.CARD);
                Theme.drawRound(g2, 0, 0, getWidth() - 1, getHeight() - 1, 14, Theme.OUTLINE, 1f);
                g2.dispose();
            }
        };
        searchBox.setOpaque(false);
        searchBox.setBorder(BorderFactory.createEmptyBorder(0, 12, 0, 12));
        JComponent searchIcon = new JComponent() {
            @Override protected void paintComponent(Graphics g) {
                Graphics2D g2 = Theme.g2(g);
                Icons.paint(g2, Icons.SEARCH, 0, (getHeight() - 16) / 2, 16, Theme.MUTED, 1.8f);
                g2.dispose();
            }
        };
        searchIcon.setPreferredSize(new Dimension(16, 16));
        searchBox.add(searchIcon, BorderLayout.WEST);
        search.setToolTipText("搜索模型");
        javax.swing.Timer debounce = new javax.swing.Timer(160, e -> refresh());
        debounce.setRepeats(false);
        search.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
            public void insertUpdate(javax.swing.event.DocumentEvent e) { debounce.restart(); }
            public void removeUpdate(javax.swing.event.DocumentEvent e) { debounce.restart(); }
            public void changedUpdate(javax.swing.event.DocumentEvent e) { debounce.restart(); }
        });
        searchBox.add(search, BorderLayout.CENTER);
        head.add(searchBox);
        head.add(Box.createVerticalStrut(9));

        // 手机版首页的导入入口：本地模型、LoRA、Civitai/直链、公告
        JPanel actions = new JPanel(new GridLayout(1, 4, 6, 0));
        actions.setOpaque(false);
        actions.setMaximumSize(new Dimension(Integer.MAX_VALUE, 32));
        actions.add(smallAction("导入模型", Icons.IMPORT, this::importModel));
        actions.add(smallAction("导入LoRA", Icons.SPARK, this::importLora));
        actions.add(smallAction("在线模型", Icons.DOWNLOAD, this::openOnlineDialog));
        actions.add(smallAction("公告", Icons.BELL, this::showAnnouncement));
        head.add(actions);
        head.add(Box.createVerticalStrut(11));

        // 分栏
        JPanel tabs = UI.hbox();
        tabCpu = tabButton("CPU 模型", 0);
        tabNpu = tabButton("NPU 模型", 1);
        tabs.add(tabCpu);
        tabs.add(Box.createHorizontalStrut(8));
        tabs.add(tabNpu);
        tabs.add(Box.createHorizontalGlue());
        head.add(tabs);
        head.add(Box.createVerticalStrut(12));
        root.add(head, BorderLayout.NORTH);

        JPanel listWrap = new JPanel(new BorderLayout());
        listWrap.setOpaque(false);
        listWrap.setBorder(BorderFactory.createEmptyBorder(0, 0, 12, 0));
        list.setOpaque(false);
        listWrap.add(list, BorderLayout.NORTH);
        root.add(UI.scroll(listWrap), BorderLayout.CENTER);

        refresh();
    }

    private JComponent smallAction(String text, int icon, Runnable action) {
        JComponent c = new JComponent() {
            boolean hover;
            {
                setPreferredSize(new Dimension(10, 32));
                setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
                addMouseListener(new MouseAdapter() {
                    public void mouseEntered(MouseEvent e) { hover = true; repaint(); }
                    public void mouseExited(MouseEvent e) { hover = false; repaint(); }
                    public void mouseClicked(MouseEvent e) { action.run(); }
                });
            }
            @Override protected void paintComponent(Graphics g) {
                Graphics2D g2 = Theme.g2(g);
                Theme.fillRound(g2, 0, 0, getWidth(), getHeight(), 12, hover ? Theme.CARD_HI : Theme.CARD);
                Theme.drawRound(g2, 0, 0, getWidth() - 1, getHeight() - 1, 12, Theme.OUTLINE, 1f);
                Icons.paint(g2, icon, 7, (getHeight() - 14) / 2, 14, Theme.PRIMARY, 1.7f);
                g2.setFont(Theme.medium(10.5f));
                g2.setColor(Theme.TEXT);
                FontMetrics fm = g2.getFontMetrics();
                g2.drawString(text, 25, (getHeight() - fm.getHeight()) / 2 + fm.getAscent());
                g2.dispose();
            }
        };
        return c;
    }

    private void importModel() {
        JFileChooser fc = new JFileChooser();
        fc.setDialogTitle("导入本地 safetensors / ckpt / gguf 模型");
        fc.setFileFilter(new javax.swing.filechooser.FileNameExtensionFilter("模型 (*.safetensors, *.ckpt, *.gguf)", "safetensors", "ckpt", "gguf"));
        if (fc.showOpenDialog(root) != JFileChooser.APPROVE_OPTION) return;
        File src = fc.getSelectedFile();
        UI.toast(root, "正在校验并导入模型…");
        new Thread(() -> {
            try {
                Catalog.Model m = Catalog.importModel(src.toPath());
                SwingUtilities.invokeLater(() -> {
                    tab = 0; tabCpu.repaint(); tabNpu.repaint(); refresh();
                    win.openGenerate(m);
                    UI.toast(root, "模型已导入：" + m.title());
                });
            } catch (Exception ex) {
                SwingUtilities.invokeLater(() -> UI.toast(root, "导入失败：" + ex.getMessage()));
            }
        }, "import-model").start();
    }

    private void importLora() {
        JFileChooser fc = new JFileChooser();
        fc.setDialogTitle("导入 LoRA 文件");
        fc.setFileFilter(new javax.swing.filechooser.FileNameExtensionFilter("LoRA (*.safetensors, *.pt, *.ckpt)", "safetensors", "pt", "ckpt"));
        if (fc.showOpenDialog(root) != JFileChooser.APPROVE_OPTION) return;
        new Thread(() -> {
            try {
                Catalog.Lora l = Catalog.importLora(fc.getSelectedFile().toPath());
                SwingUtilities.invokeLater(() -> UI.toast(root, "LoRA 已导入：" + l.name + " · 在生成页选择"));
            } catch (Exception ex) {
                SwingUtilities.invokeLater(() -> UI.toast(root, "LoRA 导入失败：" + ex.getMessage()));
            }
        }, "import-lora").start();
    }

    private void openOnlineDialog() {
        JDialog dlg = new JDialog(SwingUtilities.getWindowAncestor(root), "在线导入模型", Dialog.ModalityType.APPLICATION_MODAL);
        dlg.setUndecorated(true);
        JPanel panel = new JPanel();
        panel.setBackground(Theme.SURFACE);
        panel.setLayout(new BoxLayout(panel, BoxLayout.Y_AXIS));
        panel.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(new Color(0x343958), 1),
                BorderFactory.createEmptyBorder(18, 18, 18, 18)));
        JLabel title = UI.label("在线导入模型", Theme.bold(17f), Theme.TEXT);
        title.setAlignmentX(Component.LEFT_ALIGNMENT);
        panel.add(title);
        panel.add(Box.createVerticalStrut(5));
        JLabel hint = UI.label("Civitai 版本 ID 或模型直链，支持断点续传与 safetensors 校验", Theme.regular(11f), Theme.MUTED);
        hint.setAlignmentX(Component.LEFT_ALIGNMENT);
        panel.add(hint);
        panel.add(Box.createVerticalStrut(12));
        JLabel k1 = UI.label("Civitai 模型版本 ID", Theme.medium(11.5f), Theme.MUTED);
        k1.setAlignmentX(Component.LEFT_ALIGNMENT); panel.add(k1);
        Widgets.TextField verField = new Widgets.TextField("例如 128713（不是模型 ID）");
        verField.setMaximumSize(new Dimension(Integer.MAX_VALUE, 40)); verField.setPreferredSize(new Dimension(340, 40));
        verField.setAlignmentX(Component.LEFT_ALIGNMENT); panel.add(verField);
        panel.add(Box.createVerticalStrut(8));
        JLabel k2 = UI.label("Civitai API Key（可选，只发给 civitai.com）", Theme.medium(11.5f), Theme.MUTED);
        k2.setAlignmentX(Component.LEFT_ALIGNMENT); panel.add(k2);
        Widgets.TextField keyField = new Widgets.TextField("遇到 401/403 时填写");
        keyField.setText(Prefs.get("civitai_key", ""));
        keyField.setMaximumSize(new Dimension(Integer.MAX_VALUE, 40)); keyField.setPreferredSize(new Dimension(340, 40));
        keyField.setAlignmentX(Component.LEFT_ALIGNMENT); panel.add(keyField);
        panel.add(Box.createVerticalStrut(8));
        JLabel k3 = UI.label("或直接填写 .safetensors 下载直链", Theme.medium(11.5f), Theme.MUTED);
        k3.setAlignmentX(Component.LEFT_ALIGNMENT); panel.add(k3);
        Widgets.TextField urlField = new Widgets.TextField("https://…/model.safetensors");
        urlField.setMaximumSize(new Dimension(Integer.MAX_VALUE, 40)); urlField.setPreferredSize(new Dimension(340, 40));
        urlField.setAlignmentX(Component.LEFT_ALIGNMENT); panel.add(urlField);
        panel.add(Box.createVerticalStrut(14));
        JPanel btns = UI.hbox();
        btns.setAlignmentX(Component.LEFT_ALIGNMENT);
        Widgets.MButton go = new Widgets.MButton("开始下载", Widgets.MButton.Kind.PRIMARY);
        go.setFont(Theme.bold(12.5f));
        go.addActionListener(e -> {
            String key = keyField.getText().trim();
            if (!key.isBlank() || !Prefs.get("civitai_key", "").equals(key)) Prefs.put("civitai_key", key);
            String vid = verField.getText().trim();
            String url = urlField.getText().trim();
            dlg.dispose();
            if (!url.isBlank()) {
                String fn = url.replaceAll("[?#].*$", "");
                int slash = fn.lastIndexOf('/');
                if (slash >= 0) fn = fn.substring(slash + 1);
                downloadRemote(url, fn, AppEnv.modelsDir, "", false);
            } else if (!vid.isBlank()) {
                long id;
                try { id = Long.parseLong(vid.replaceAll("\\D", "")); } catch (Exception ex) { UI.toast(root, "请填写正确的数字版本 ID"); return; }
                downloadCivitai(id, key, false);
            } else UI.toast(root, "请填写 Civitai 版本 ID 或模型直链");
        });
        Widgets.MButton cancel = new Widgets.MButton("取消", Widgets.MButton.Kind.GHOST);
        cancel.setFont(Theme.bold(12.5f));
        cancel.addActionListener(e -> dlg.dispose());
        btns.add(go); btns.add(Box.createHorizontalStrut(8)); btns.add(cancel);
        panel.add(btns);
        dlg.setContentPane(panel);
        dlg.pack();
        dlg.setSize(Math.max(380, dlg.getWidth()), dlg.getHeight());
        dlg.setLocationRelativeTo(root);
        dlg.setVisible(true);
    }

    private void downloadCivitai(long versionId, String key, boolean lora) {
        UI.toast(root, "正在解析 Civitai 下载源…");
        new Thread(() -> {
            try {
                RemoteExtras.CivitaiFile f = RemoteExtras.resolveCivitaiDownload(versionId);
                boolean isLora = lora || f.type.toLowerCase(Locale.ROOT).contains("lora");
                Path dir = isLora ? AppEnv.lorasDir : AppEnv.modelsDir;
                downloadRemote(f.downloadUrl, f.name, dir, key, isLora);
            } catch (Exception ex) {
                SwingUtilities.invokeLater(() -> UI.toast(root, "Civitai 下载失败：" + ex.getMessage()));
            }
        }, "civitai-resolve").start();
    }

    private void downloadRemote(String url, String fileName, Path dir, String key, boolean lora) {
        UI.toast(root, "开始下载 " + fileName);
        new Thread(() -> {
            try {
                Path p = Downloader.downloadUrl(url, fileName, dir, key, null);
                SwingUtilities.invokeLater(() -> {
                    Catalog.scanCustom(); Catalog.scanLoras(); refresh();
                    UI.toast(root, (lora ? "LoRA " : "模型 ") + p.getFileName() + " 下载完成");
                });
            } catch (Exception ex) {
                SwingUtilities.invokeLater(() -> UI.toast(root, "下载失败：" + ex.getMessage()));
            }
        }, "remote-download").start();
    }

    private void showAnnouncement() {
        UI.toast(root, "正在加载最新公告…");
        new Thread(() -> {
            try {
                RemoteExtras.Announcement a = RemoteExtras.latestAnnouncement();
                SwingUtilities.invokeLater(() -> showLongMessage(a.title, a.content));
            } catch (Exception ex) {
                SwingUtilities.invokeLater(() -> UI.toast(root, "公告加载失败：" + ex.getMessage()));
            }
        }, "announcement").start();
    }

    public static void showLongMessage(String title, String content) {
        JTextArea area = new JTextArea(content == null ? "" : content);
        area.setEditable(false); area.setLineWrap(true); area.setWrapStyleWord(true);
        area.setFont(Theme.regular(12.5f)); area.setForeground(Theme.TEXT); area.setBackground(Theme.CARD);
        area.setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));
        JScrollPane sp = new JScrollPane(area);
        sp.setPreferredSize(new Dimension(340, 330));
        sp.setBorder(BorderFactory.createLineBorder(Theme.OUTLINE));
        JOptionPane.showMessageDialog(null, sp, title == null ? "公告" : title, JOptionPane.INFORMATION_MESSAGE);
    }

    private JComponent tabButton(String text, int idx) {
        JComponent c = new JComponent() {
            boolean hover;
            {
                setPreferredSize(new Dimension(104, 34));
                setMaximumSize(new Dimension(104, 34));
                setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
                addMouseListener(new MouseAdapter() {
                    public void mouseEntered(MouseEvent e) { hover = true; repaint(); }
                    public void mouseExited(MouseEvent e) { hover = false; repaint(); }
                    public void mouseClicked(MouseEvent e) { tab = idx; refresh(); tabCpu.repaint(); tabNpu.repaint(); }
                });
            }
            @Override protected void paintComponent(Graphics g) {
                Graphics2D g2 = Theme.g2(g);
                boolean sel = tab == idx;
                Color bg = sel ? Theme.PRIMARY : (hover ? Theme.CARD_HI : Theme.CARD);
                Theme.fillRound(g2, 0, 0, getWidth(), getHeight(), 17, bg);
                if (!sel) Theme.drawRound(g2, 0, 0, getWidth() - 1, getHeight() - 1, 17, Theme.OUTLINE, 1f);
                g2.setFont(Theme.bold(12.5f));
                g2.setColor(sel ? Theme.ON_PRIMARY : Theme.MUTED);
                FontMetrics fm = g2.getFontMetrics();
                g2.drawString(text, (getWidth() - fm.stringWidth(text)) / 2, (getHeight() - fm.getHeight()) / 2 + fm.getAscent());
                g2.dispose();
            }
        };
        return c;
    }

    public void refresh() {
        Catalog.scanCustom();
        Catalog.scanLoras();
        String q = search.getText().trim().toLowerCase(Locale.ROOT);
        list.removeAll();
        cards.clear();
        int ready = 0;
        int shown = 0;
        int cpuTotal = 0, cpuReady = 0, customs = 0;
        for (Catalog.Model m : Catalog.models) if (!m.npu) {
            cpuTotal++; if (m.ready()) cpuReady++; if (m.custom) customs++;
        }
        for (Catalog.Model m : Catalog.models) {
            if ((tab == 0) != !m.npu) continue;
            if (m.ready()) ready++;
            if (!q.isEmpty() && !(m.title() + " " + m.name + " " + m.id + " " + m.desc).toLowerCase(Locale.ROOT).contains(q)) continue;
            ModelCard c = new ModelCard(m);
            cards.add(c);
            list.add(c);
            list.add(Box.createVerticalStrut(9));
            shown++;
        }
        if (shown == 0) {
            JPanel empty = UI.vbox();
            empty.setBorder(BorderFactory.createEmptyBorder(40, 10, 10, 10));
            JLabel e = UI.label("没有匹配的模型", Theme.medium(13f), Theme.MUTED);
            e.setAlignmentX(Component.LEFT_ALIGNMENT);
            empty.add(e);
            list.add(empty);
        }
        countLabel.setText("就绪 " + ready + " · 共 " + shown);
        if (subtitleLabel != null) subtitleLabel.setText("CPU 本地推理 · " + cpuTotal + " 个模型（已就绪 " + cpuReady
                + (customs > 0 ? " · 本地 " + customs : "") + "）");
        list.revalidate();
        list.repaint();
    }

    @Override public JComponent root() { return root; }

    @Override public void onShow() {
        refresh();
    }

    /** 单个模型卡片。 */
    class ModelCard extends JPanel {
        final Catalog.Model m;
        double progress = -1;
        JComponent action;
        JLabel actionLabel;
        JLabel sizeLabel;
        String speedText = "";
        long downloaded, totalBytes;

        ModelCard(Catalog.Model m) {
            this.m = m;
            setOpaque(false);
            setLayout(new BorderLayout(12, 0));
            setBorder(BorderFactory.createEmptyBorder(12, 12, 12, 12));
            setMaximumSize(new Dimension(Integer.MAX_VALUE, 92));
            setPreferredSize(new Dimension(10, 92));
            setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));

            // 旧版只给卡片背景绑了鼠标事件；Swing 的点击会落到 JLabel 子组件，
            // 点模型名/说明/大小完全没反应，看起来就是“下载/使用按钮点不动”。
            // 这里把同一套点击逻辑递归绑到卡片所有非按钮子组件。
            MouseAdapter cardClick = new MouseAdapter() {
                public void mouseClicked(MouseEvent e) {
                    if (m.npu) { UI.toast(HomeScreen.this.root, "电脑版为 CPU 引擎，暂不支持 NPU 模型"); return; }
                    if (!m.ready()) {
                        if (progress >= 0) { Downloader.cancel(); UI.toast(HomeScreen.this.root, "已暂停，下次下载会续传"); }
                        else startDownload();
                        return;
                    }
                    win.openGenerate(m);
                }
            };
            addMouseListener(cardClick);

            JComponent thumb = new JComponent() {
                @Override protected void paintComponent(Graphics g) {
                    Graphics2D g2 = Theme.g2(g);
                    GradientPaint gp = new GradientPaint(0, 0, grad(m.id, 0), getWidth(), getHeight(), grad(m.id, 1));
                    g2.setPaint(gp);
                    g2.fillRoundRect(0, 0, getWidth(), getHeight(), 14, 14);
                    String ini = initials(m.title());
                    g2.setFont(Theme.bold(17f));
                    g2.setColor(new Color(255, 255, 255, 220));
                    FontMetrics fm = g2.getFontMetrics();
                    g2.drawString(ini, (getWidth() - fm.stringWidth(ini)) / 2, (getHeight() - fm.getHeight()) / 2 + fm.getAscent());
                    g2.dispose();
                }
            };
            thumb.setPreferredSize(new Dimension(58, 58));
            thumb.setMaximumSize(new Dimension(58, 58));
            add(thumb, BorderLayout.WEST);

            JPanel body = new JPanel();
            body.setOpaque(false);
            body.setLayout(new BoxLayout(body, BoxLayout.Y_AXIS));
            JPanel nameRow = UI.hbox();
            nameRow.setOpaque(false);
            JLabel name = UI.label(m.title(), Theme.bold(14f), Theme.TEXT);
            nameRow.add(name);
            nameRow.add(Box.createHorizontalStrut(7));
            nameRow.add(chip(m.custom ? "本地" : m.npu ? "NPU" : "CPU",
                    m.custom ? new Color(0x24304A) : m.npu ? new Color(0x4A3B23) : new Color(0x243B33),
                    m.custom ? Theme.BLUE : m.npu ? new Color(0xFFC46B) : Theme.GREEN));
            nameRow.add(Box.createHorizontalGlue());
            body.add(nameRow);
            body.add(Box.createVerticalStrut(3));
            JLabel desc = UI.label(m.desc.isEmpty() ? m.id : m.desc, Theme.regular(11.5f), Theme.MUTED);
            body.add(desc);
            body.add(Box.createVerticalStrut(5));
            JLabel size = UI.label((m.sizeText.isEmpty() ? "" : m.sizeText + " · ") + (m.custom ? "本地导入可用" : (m.ready() ? "已就绪" : "未下载")),
                    Theme.medium(10.5f), m.ready() ? Theme.GREEN : Theme.MUTED);
            sizeLabel = size;
            body.add(size);
            add(body, BorderLayout.CENTER);

            JPanel right = new JPanel();
            right.setOpaque(false);
            right.setLayout(new BoxLayout(right, BoxLayout.Y_AXIS));
            actionLabel = UI.label(m.npu ? "不支持" : (m.ready() ? "使用" : "下载"), Theme.bold(12f),
                    m.npu ? Theme.MUTED : (m.ready() ? Theme.ON_PRIMARY : Theme.TEXT));
            action = new JComponent() {
                boolean hover;
                {
                    setPreferredSize(new Dimension(62, 32));
                    setMaximumSize(new Dimension(62, 32));
                    setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
                    addMouseListener(new MouseAdapter() {
                        public void mouseEntered(MouseEvent e) { hover = true; repaint(); }
                        public void mouseExited(MouseEvent e) { hover = false; repaint(); }
                        public void mouseClicked(MouseEvent e) {
                            e.consume();
                            if (m.npu) { UI.toast(root, "电脑版为 CPU 引擎，暂不支持 NPU 模型"); return; }
                            if (m.ready()) win.openGenerate(m);
                            else startDownload();
                        }
                    });
                }
                @Override protected void paintComponent(Graphics g) {
                    Graphics2D g2 = Theme.g2(g);
                    boolean ready = m.ready();
                    Color bg = m.npu ? Theme.CARD : ready ? Theme.PRIMARY : (hover ? new Color(0x32375C) : new Color(0x272C4C));
                    Theme.fillRound(g2, 0, 0, getWidth(), getHeight(), 16, bg);
                    if (!ready) Theme.drawRound(g2, 0, 0, getWidth() - 1, getHeight() - 1, 16, new Color(0x3A4066), 1f);
                    g2.setFont(Theme.bold(12f));
                    g2.setColor(m.npu ? Theme.MUTED : ready ? Theme.ON_PRIMARY : Theme.GOLD);
                    String t = progress >= 0 ? (int) (progress * 100) + "%" : actionLabel.getText();
                    FontMetrics fm = g2.getFontMetrics();
                    g2.drawString(t, (getWidth() - fm.stringWidth(t)) / 2, (getHeight() - fm.getHeight()) / 2 + fm.getAscent());
                    g2.dispose();
                }
            };
            right.add(Box.createVerticalGlue());
            right.add(action);
            right.add(Box.createVerticalGlue());
            add(right, BorderLayout.EAST);

            bindClick(cardClick, thumb, body, nameRow, name, desc, size);
            if (m.custom) attachCustomMenu(this, thumb, body, nameRow, name, desc, size);
        }

        private void attachCustomMenu(Component... comps) {
            JPopupMenu menu = new JPopupMenu();
            JMenuItem rename = new JMenuItem("重命名显示名称…");
            rename.addActionListener(e -> {
                String n = (String) JOptionPane.showInputDialog(root, "输入新的模型显示名称（留空恢复文件名）",
                        "重命名模型", JOptionPane.PLAIN_MESSAGE, null, null, m.title());
                if (n == null) return;
                Catalog.renameCustom(m, n);
                refresh();
            });
            JMenuItem del = new JMenuItem("删除本地模型文件");
            del.addActionListener(e -> {
                int r = JOptionPane.showConfirmDialog(root, "从电脑删除本地模型文件 " + m.fileName + "？", "删除模型",
                        JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE);
                if (r != JOptionPane.YES_OPTION) return;
                try { Catalog.deleteCustom(m); refresh(); UI.toast(root, "已删除"); }
                catch (Exception ex) { UI.toast(root, "删除失败：" + ex.getMessage()); }
            });
            JMenuItem open = new JMenuItem("打开模型所在目录");
            open.addActionListener(e -> AppEnv.open(AppEnv.modelsDir));
            menu.add(rename); menu.add(open); menu.addSeparator(); menu.add(del);
            for (Component c : comps) if (c instanceof JComponent jc) jc.setComponentPopupMenu(menu);
        }

        private void bindClick(MouseAdapter adapter, Component... comps) {
            for (Component c : comps) {
                if (c instanceof JComponent jc) {
                    jc.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
                    jc.addMouseListener(adapter);
                }
            }
        }

        void startDownload() {
            if (progress >= 0 || m.custom) return;
            progress = 0;
            action.repaint();
            new Thread(() -> {
                try {
                    Downloader.download(m, (done, total, speed) -> SwingUtilities.invokeLater(() -> {
                        progress = total > 0 ? Math.min(0.99, done / (double) total) : 0.5;
                        downloaded = done;
                        totalBytes = total;
                        speedText = speed == null ? "" : speed;
                        if (sizeLabel != null) {
                            String pct = total > 0
                                    ? String.format(Locale.ROOT, "%.0f%%", done * 100.0 / total)
                                    : String.format(Locale.ROOT, "%.1f MB", done / 1048576.0);
                            sizeLabel.setText("下载中 " + pct
                                    + (speedText.isEmpty() ? "" : " · " + speedText)
                                    + (total > 0 ? " · " + String.format(Locale.ROOT, "%.1f/%.1f GB",
                                    done / 1073741824.0, total / 1073741824.0) : ""));
                        }
                        repaint();
                        action.repaint();
                    }));
                    SwingUtilities.invokeLater(() -> {
                        progress = -1;
                        UI.toast(root, m.title() + " 下载完成");
                        refresh();
                    });
                } catch (Exception ex) {
                    SwingUtilities.invokeLater(() -> {
                        progress = -1;
                        if (sizeLabel != null) sizeLabel.setText((m.sizeText.isEmpty() ? "" : m.sizeText + " · ") + "未下载 · 点击重试");
                        UI.toast(root, "下载失败：" + (ex.getMessage() == null ? "网络错误" : ex.getMessage()));
                        refresh();
                    });
                }
            }, "model-dl").start();
        }

        @Override protected void paintComponent(Graphics g) {
            Graphics2D g2 = Theme.g2(g);
            boolean sel = win.currentModel == m;
            Theme.fillRound(g2, 0, 0, getWidth() - 1, getHeight() - 1, Theme.RADIUS, Theme.CARD);
            if (sel) Theme.drawRound(g2, 0, 0, getWidth() - 1, getHeight() - 1, Theme.RADIUS, Theme.PRIMARY, 1.4f);
            if (progress >= 0) {
                Shape clip = new RoundRectangle2D.Double(0, 0, getWidth() - 1, getHeight() - 1, Theme.RADIUS, Theme.RADIUS);
                Shape old = g2.getClip();
                g2.clip(clip);
                g2.setColor(new Color(0x33385C));
                g2.fillRect(0, getHeight() - 4, getWidth(), 4);
                g2.setColor(Theme.PRIMARY);
                g2.fillRect(0, getHeight() - 4, (int) (getWidth() * progress), 4);
                g2.setClip(old);
            }
            g2.dispose();
            super.paintComponent(g);
        }
    }

    static Color grad(String id, int idx) {
        int h = Math.abs(id.hashCode());
        float hue = (h % 360) / 360f;
        Color a = Color.getHSBColor(hue, 0.45f, 0.55f);
        Color b = Color.getHSBColor((hue + 0.08f) % 1f, 0.55f, 0.32f);
        return idx == 0 ? a : b;
    }

    static String initials(String name) {
        String s = name.replaceAll("[^A-Za-z0-9\\u4e00-\\u9fa5]", "");
        if (s.isEmpty()) return "AI";
        if (s.length() <= 2) return s.toUpperCase(Locale.ROOT);
        return s.substring(0, 2).toUpperCase(Locale.ROOT);
    }

    static JComponent chip(String text, Color bg, Color fg) {
        return new JComponent() {
            {
                setPreferredSize(new Dimension(34, 17));
                setMaximumSize(new Dimension(34, 17));
            }
            @Override protected void paintComponent(Graphics g) {
                Graphics2D g2 = Theme.g2(g);
                Theme.fillRound(g2, 0, 0, getWidth(), getHeight(), 8, bg);
                g2.setFont(Theme.bold(9f));
                g2.setColor(fg);
                FontMetrics fm = g2.getFontMetrics();
                g2.drawString(text, (getWidth() - fm.stringWidth(text)) / 2, (getHeight() - fm.getHeight()) / 2 + fm.getAscent());
                g2.dispose();
            }
        };
    }
}

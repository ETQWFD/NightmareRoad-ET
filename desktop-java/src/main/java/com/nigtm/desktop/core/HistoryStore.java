package com.nigtm.desktop.core;

import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/** 本地生成历史：保存到数据目录 history.json，重启后仍可查看和复用参数。 */
public final class HistoryStore {
    public static final class Entry {
        public String file, prompt = "", negative = "", model = "", modelName = "", mode = "txt2img",
                sampler = "dpm", lora = "", controlImage = "", controlNet = "";
        public int steps = 20, width = 512, height = 512, seed = -1;
        public double cfg = 7.0, loraWeight = 0.8, strength = 0.6, controlStrength = 0.9;
        public long ts = System.currentTimeMillis();
        public Path path() {
            try { return Path.of(file); } catch (Exception e) { return AppEnv.outputsDir.resolve(file); }
        }
    }

    public static final List<Entry> entries = new ArrayList<>();
    private static Path file;

    public static void load() {
        file = AppEnv.dataDir.resolve("history.json");
        entries.clear();
        if (!Files.isRegularFile(file)) return;
        try {
            Object root = Json.parse(Files.readString(file, StandardCharsets.UTF_8));
            List<Object> arr = root instanceof Map<?, ?> m ? Json.arr(m.get("items")) : Json.arr(root);
            for (Object o : arr) {
                Map<String, Object> m = Json.obj(o);
                Entry e = new Entry();
                e.file = Json.str(m.get("file"), "");
                e.prompt = Json.str(m.get("prompt"), "");
                e.negative = Json.str(m.get("negative"), "");
                e.model = Json.str(m.get("model"), "");
                e.modelName = Json.str(m.get("modelName"), e.model);
                e.mode = Json.str(m.get("mode"), "txt2img");
                e.sampler = Json.str(m.get("sampler"), "dpm");
                e.lora = Json.str(m.get("lora"), "");
                e.controlImage = Json.str(m.get("controlImage"), "");
                e.controlNet = Json.str(m.get("controlNet"), "");
                e.controlStrength = dbl(m.get("controlStrength"), 0.9);
                e.steps = Json.num(m.get("steps"), 20);
                e.width = Json.num(m.get("width"), 512);
                e.height = Json.num(m.get("height"), 512);
                e.seed = Json.num(m.get("seed"), -1);
                e.cfg = dbl(m.get("cfg"), 7.0);
                e.loraWeight = dbl(m.get("loraWeight"), 0.8);
                e.strength = dbl(m.get("strength"), 0.6);
                e.ts = (long) dbl(m.get("ts"), e.ts);
                if (!e.file.isBlank()) entries.add(e);
            }
        } catch (Exception ignored) {}
        entries.sort((a, b) -> Long.compare(b.ts, a.ts));
    }

    public static synchronized void append(Entry e) {
        if (e == null || e.file == null || e.file.isBlank()) return;
        entries.add(0, e);
        while (entries.size() > 240) entries.remove(entries.size() - 1);
        save();
    }

    public static synchronized void remove(Entry e, boolean deleteImage) {
        entries.remove(e);
        if (deleteImage) {
            try { Files.deleteIfExists(e.path()); } catch (Exception ignored) {}
        }
        save();
    }

    public static synchronized void save() {
        if (file == null) file = AppEnv.dataDir.resolve("history.json");
        try {
            StringBuilder b = new StringBuilder("{\"items\":[\n");
            for (int i = 0; i < entries.size(); i++) {
                Entry e = entries.get(i);
                if (i > 0) b.append(",\n");
                b.append("  {\"file\":").append(Json.esc(e.file))
                        .append(",\"prompt\":").append(Json.esc(e.prompt))
                        .append(",\"negative\":").append(Json.esc(e.negative))
                        .append(",\"model\":").append(Json.esc(e.model))
                        .append(",\"modelName\":").append(Json.esc(e.modelName))
                        .append(",\"mode\":").append(Json.esc(e.mode))
                        .append(",\"sampler\":").append(Json.esc(e.sampler))
                        .append(",\"lora\":").append(Json.esc(e.lora))
                        .append(",\"controlImage\":").append(Json.esc(e.controlImage))
                        .append(",\"controlNet\":").append(Json.esc(e.controlNet))
                        .append(",\"controlStrength\":").append(e.controlStrength)
                        .append(",\"steps\":").append(e.steps)
                        .append(",\"width\":").append(e.width)
                        .append(",\"height\":").append(e.height)
                        .append(",\"seed\":").append(e.seed)
                        .append(",\"cfg\":").append(e.cfg)
                        .append(",\"loraWeight\":").append(e.loraWeight)
                        .append(",\"strength\":").append(e.strength)
                        .append(",\"ts\":").append(e.ts).append('}');
            }
            b.append("\n]}\n");
            Files.writeString(file, b.toString(), StandardCharsets.UTF_8);
        } catch (Exception ignored) {}
    }

    private static double dbl(Object o, double def) {
        if (o instanceof Number n) return n.doubleValue();
        try { return Double.parseDouble(String.valueOf(o)); } catch (Exception e) { return def; }
    }
}
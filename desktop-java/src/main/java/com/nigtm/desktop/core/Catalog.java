package com.nigtm.desktop.core;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/** models.json 模型目录。 */
public final class Catalog {
    public static final class Model {
        public String id, name, tab, badge, prompt, negative, desc, sizeText, fileName, hfPath, cnUrl;
        public boolean npu;
        public Path localPath() { return AppEnv.modelsDir.resolve(fileName); }
        public boolean ready() {
            try {
                Path p = localPath();
                return Files.isRegularFile(p) && Files.size(p) > 1024 * 1024
                        && !Files.exists(p.resolveSibling(fileName + ".part"));
            } catch (Exception e) { return false; }
        }
        public String downloadUrl() { return "https://huggingface.co/" + hfPath; }
        public String mirrorUrl() { return "https://hf-mirror.com/" + hfPath; }
    }

    public static final List<Model> models = new ArrayList<>();
    public static final List<String> samplers = new ArrayList<>();
    public static String lockReason = "电脑版当前为 CPU 引擎，该手机 NPU/QNN 专属模型暂不支持在电脑运行。";

    public static void load() {
        models.clear();
        samplers.clear();
        String text = null;
        try (InputStream in = Catalog.class.getResourceAsStream("/assets/models.json")) {
            if (in != null) text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (Exception ignored) {}
        if (text == null) {
            for (Path p : List.of(AppEnv.appDir.resolve("assets/models.json"),
                    AppEnv.appDir.resolve("models.json"))) {
                if (Files.exists(p)) {
                    try { text = Files.readString(p, StandardCharsets.UTF_8); break; } catch (IOException ignored) {}
                }
            }
        }
        if (text == null) return;
        Map<String, Object> root = Json.obj(Json.parse(text));
        Object lr = root.get("lock_reason");
        if (lr instanceof Map<?, ?> m && m.get("zh") != null) lockReason = String.valueOf(m.get("zh"));
        for (Object s : Json.arr(root.get("samplers"))) samplers.add(String.valueOf(s));
        if (samplers.isEmpty()) samplers.addAll(List.of("dpm", "dpm_karras", "euler", "euler_a", "lcm"));
        for (Object o : Json.arr(root.get("models"))) {
            Map<String, Object> m = Json.obj(o);
            Model md = new Model();
            md.id = Json.str(m.get("id"), "");
            md.name = Json.str(m.get("name"), md.id);
            md.tab = Json.str(m.get("tab"), "cpu");
            md.badge = Json.str(m.get("badge"), md.tab.toUpperCase());
            md.npu = !"cpu".equalsIgnoreCase(md.tab);
            Map<String, Object> desc = Json.obj(m.get("desc"));
            md.desc = Json.str(desc.get("zh"), "");
            Map<String, Object> size = Json.obj(m.get("size"));
            md.sizeText = Json.str(size.get("zh"), "");
            md.prompt = Json.str(m.get("prompt"), "");
            md.negative = Json.str(m.get("negative"), "");
            List<Object> files = Json.arr(m.get("files"));
            if (!files.isEmpty()) {
                Map<String, Object> f = Json.obj(files.get(0));
                md.hfPath = Json.str(f.get("hf"), "");
                md.cnUrl = Json.str(f.get("cn"), "");
                md.fileName = Json.str(f.get("rel"), md.id + ".safetensors");
            } else { md.fileName = md.id + ".safetensors"; md.hfPath = ""; md.cnUrl = ""; }
            models.add(md);
        }
    }

    public static Model byId(String id) {
        for (Model m : models) if (m.id.equals(id)) return m;
        return null;
    }
}

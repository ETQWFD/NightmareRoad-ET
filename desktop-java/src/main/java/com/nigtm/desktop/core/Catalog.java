package com.nigtm.desktop.core;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/** models.json 内置模型目录 + 本地导入模型 / LoRA 扫描。 */
public final class Catalog {
    public static final class Model {
        public String id, name, tab, badge, prompt, negative, desc, sizeText, fileName, hfPath, cnUrl;
        public boolean npu;
        public boolean custom;
        public long bytes;
        public Path sourcePath;
        public Path localPath() { return sourcePath != null ? sourcePath : AppEnv.modelsDir.resolve(fileName); }
        public boolean ready() {
            try {
                Path p = localPath();
                return Files.isRegularFile(p) && Files.size(p) > 1024 * 1024
                        && !Files.exists(p.resolveSibling(fileName + ".part"));
            } catch (Exception e) { return false; }
        }
        public String downloadUrl() { return "https://huggingface.co/" + hfPath; }
        public String mirrorUrl() { return "https://hf-mirror.com/" + hfPath; }
        public String displaySize() {
            try {
                long n = bytes > 0 ? bytes : Files.size(localPath());
                return String.format(Locale.ROOT, "%.2f GB", n / 1073741824.0);
            } catch (Exception e) { return sizeText; }
        }
        public String title() {
            if (!custom) return name;
            String saved = Prefs.get("model_name:" + fileName, "");
            return saved.isBlank() ? name : saved;
        }
    }

    public static final class Lora {
        public String fileName, name;
        public Path path;
        public long bytes;
        public String sizeText() { return String.format(Locale.ROOT, "%.0f MB", bytes / 1048576.0); }
    }

    public static final List<Model> models = new ArrayList<>();
    public static final List<Lora> loras = new ArrayList<>();
    public static final List<String> samplers = new ArrayList<>();
    public static String lockReason = "电脑版当前为 CPU 引擎，该手机 NPU/QNN 专属模型暂不支持在电脑运行。";

    public static void load() {
        loadBuiltins();
        scanCustom();
        scanLoras();
    }

    private static void loadBuiltins() {
        models.clear();
        samplers.clear();
        String text = null;
        try (InputStream in = Catalog.class.getResourceAsStream("/assets/models.json")) {
            if (in != null) text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (Exception ignored) {}
        if (text == null) {
            try (InputStream in = Catalog.class.getResourceAsStream("/models.json")) {
                if (in != null) text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            } catch (Exception ignored) {}
        }
        if (text == null) {
            for (Path p : List.of(AppEnv.appDir.resolve("assets/models.json"),
                    AppEnv.appDir.resolve("models.json"), AppEnv.dataDir.resolve("assets/models.json"))) {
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

    /** 扫描本地模型目录：没有对应内置条目的 safetensors/ckpt/gguf 作为自定义模型出现。 */
    public static void scanCustom() {
        models.removeIf(m -> m.custom);
        Set<String> builtinNames = new HashSet<>();
        for (Model m : models) builtinNames.add(m.fileName.toLowerCase(Locale.ROOT));
        if (!Files.isDirectory(AppEnv.modelsDir)) return;
        List<Path> found = new ArrayList<>();
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(AppEnv.modelsDir)) {
            for (Path p : ds) {
                if (!Files.isRegularFile(p)) continue;
                String n = p.getFileName().toString();
                String low = n.toLowerCase(Locale.ROOT);
                if (!(low.endsWith(".safetensors") || low.endsWith(".ckpt") || low.endsWith(".gguf"))) continue;
                if (builtinNames.contains(low)) continue;
                found.add(p);
            }
        } catch (IOException ignored) {}
        found.sort(Comparator.comparing(p -> p.getFileName().toString().toLowerCase(Locale.ROOT)));
        for (Path p : found) {
            try {
                String fn = p.getFileName().toString();
                Model md = new Model();
                md.custom = true;
                md.id = "custom:" + fn;
                md.name = stripExt(fn);
                md.tab = "cpu";
                md.badge = "本地";
                md.fileName = fn;
                md.sourcePath = p;
                md.bytes = Files.size(p);
                md.sizeText = md.displaySize();
                md.desc = "本地导入模型 · sd-cli 直接读取";
                md.prompt = "masterpiece, best quality, highly detailed";
                md.negative = "lowres, bad anatomy, bad hands, text, watermark";
                md.hfPath = "";
                md.cnUrl = "";
                models.add(md);
            } catch (Exception ignored) {}
        }
    }

    /** 扫描 LoRA 目录；生成时通过 <lora:name:weight> 传给 sd-cli。 */
    public static void scanLoras() {
        loras.clear();
        if (!Files.isDirectory(AppEnv.lorasDir)) return;
        List<Path> found = new ArrayList<>();
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(AppEnv.lorasDir)) {
            for (Path p : ds) {
                if (!Files.isRegularFile(p)) continue;
                String low = p.getFileName().toString().toLowerCase(Locale.ROOT);
                if (low.endsWith(".safetensors") || low.endsWith(".pt") || low.endsWith(".ckpt")) found.add(p);
            }
        } catch (IOException ignored) {}
        found.sort(Comparator.comparing(p -> p.getFileName().toString().toLowerCase(Locale.ROOT)));
        for (Path p : found) {
            try {
                Lora l = new Lora();
                l.path = p;
                l.fileName = p.getFileName().toString();
                l.name = stripExt(l.fileName);
                l.bytes = Files.size(p);
                loras.add(l);
            } catch (Exception ignored) {}
        }
    }

    public static Model byId(String id) {
        for (Model m : models) if (m.id.equals(id)) return m;
        return null;
    }

    public static List<Model> cpuModels() {
        List<Model> out = new ArrayList<>();
        for (Model m : models) if (!m.npu) out.add(m);
        return out;
    }

    public static List<Model> readyModels() {
        List<Model> out = new ArrayList<>();
        for (Model m : models) if (!m.npu && m.ready()) out.add(m);
        return out;
    }

    /** 校验 safetensors 头，拦住 HTML 错误页/空文件/截断文件。 */
    public static boolean validModelFile(Path p) {
        try {
            long sz = Files.size(p);
            if (sz < 1024 * 1024) return false;
            String name = p.getFileName().toString().toLowerCase(Locale.ROOT);
            if (name.endsWith(".safetensors")) {
                byte[] b = new byte[8];
                try (InputStream in = Files.newInputStream(p)) {
                    if (in.read(b) != 8) return false;
                }
                long header = 0;
                for (int i = 0; i < 8; i++) header |= (b[i] & 0xffL) << (8 * i);
                return header > 2 && header < 128L * 1024 * 1024 && header + 8 < sz;
            }
            return true;
        } catch (Exception e) { return false; }
    }

    public static Model importModel(Path source) throws IOException {
        if (source == null || !Files.isRegularFile(source)) throw new IOException("未选择模型文件");
        String fn = source.getFileName().toString();
        String low = fn.toLowerCase(Locale.ROOT);
        if (!(low.endsWith(".safetensors") || low.endsWith(".ckpt") || low.endsWith(".gguf")))
            throw new IOException("模型仅支持 .safetensors / .ckpt / .gguf");
        if (!validModelFile(source)) throw new IOException("不是有效的模型文件（需要完整的 .safetensors / .ckpt / .gguf）");
        Files.createDirectories(AppEnv.modelsDir);
        Path target = AppEnv.modelsDir.resolve(fn);
        if (source.toAbsolutePath().normalize().equals(target.toAbsolutePath().normalize())) {
            scanCustom(); return findByFile(fn);
        }
        if (Files.exists(target)) {
            String base = stripExt(fn), ext = fn.substring(base.length());
            target = AppEnv.modelsDir.resolve(base + "_" + System.currentTimeMillis() % 100000 + ext);
            fn = target.getFileName().toString();
        }
        Path part = target.resolveSibling(fn + ".part");
        Files.copy(source, part, StandardCopyOption.REPLACE_EXISTING);
        if (!validModelFile(part)) { Files.deleteIfExists(part); throw new IOException("复制后的文件校验失败"); }
        Files.move(part, target, StandardCopyOption.REPLACE_EXISTING);
        scanCustom();
        Model m = findByFile(fn);
        if (m == null) throw new IOException("导入后无法识别模型文件");
        return m;
    }

    public static Lora importLora(Path source) throws IOException {
        if (source == null || !Files.isRegularFile(source)) throw new IOException("未选择 LoRA 文件");
        String fn = source.getFileName().toString();
        String low = fn.toLowerCase(Locale.ROOT);
        if (!(low.endsWith(".safetensors") || low.endsWith(".pt") || low.endsWith(".ckpt")))
            throw new IOException("LoRA 仅支持 .safetensors / .pt / .ckpt");
        if (Files.size(source) < 64 * 1024) throw new IOException("LoRA 文件过小，可能不完整");
        Files.createDirectories(AppEnv.lorasDir);
        Path target = AppEnv.lorasDir.resolve(fn);
        if (!source.toAbsolutePath().normalize().equals(target.toAbsolutePath().normalize())) {
            if (Files.exists(target)) {
                String base = stripExt(fn), ext = fn.substring(base.length());
                target = AppEnv.lorasDir.resolve(base + "_" + System.currentTimeMillis() % 100000 + ext);
                fn = target.getFileName().toString();
            }
            Path part = target.resolveSibling(fn + ".part");
            Files.copy(source, part, StandardCopyOption.REPLACE_EXISTING);
            Files.move(part, target, StandardCopyOption.REPLACE_EXISTING);
        }
        scanLoras();
        for (Lora l : loras) if (l.fileName.equals(fn)) return l;
        throw new IOException("导入后无法识别 LoRA");
    }

    public static void deleteCustom(Model m) throws IOException {
        if (!m.custom) throw new IOException("只能删除本地导入模型");
        Files.deleteIfExists(m.localPath());
        Files.deleteIfExists(m.localPath().resolveSibling(m.fileName + ".part"));
        Prefs.remove("model_name:" + m.fileName);
        scanCustom();
    }

    public static void deleteLora(Lora l) throws IOException {
        if (l != null) Files.deleteIfExists(l.path);
        scanLoras();
    }

    public static void renameCustom(Model m, String name) {
        if (m == null || !m.custom) return;
        String n = name == null ? "" : name.trim();
        if (n.isEmpty()) Prefs.remove("model_name:" + m.fileName);
        else Prefs.put("model_name:" + m.fileName, n);
    }

    public static Model findByFile(String fileName) {
        for (Model m : models) if (m.fileName.equalsIgnoreCase(fileName)) return m;
        return null;
    }

    public static String stripExt(String fn) {
        String low = fn.toLowerCase(Locale.ROOT);
        for (String ext : new String[]{".safetensors", ".ckpt", ".gguf", ".pt"}) {
            if (low.endsWith(ext)) return fn.substring(0, fn.length() - ext.length());
        }
        return fn;
    }
}
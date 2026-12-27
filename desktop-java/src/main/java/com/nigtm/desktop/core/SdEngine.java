package com.nigtm.desktop.core;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/** 调用 sd-cli.exe 的真实 Stable Diffusion CPU 引擎。 */
public final class SdEngine {
    public static final class Request {
        public Catalog.Model model;
        public String prompt, negative, sampler = "dpm";
        public int steps = 20, width = 512, height = 512, count = 1, seed = -1;
        public double cfg = 7.0;
        public int threads = Math.max(1, Runtime.getRuntime().availableProcessors());
        /** 可选图生图输入、重绘强度与 LoRA。 */
        public Path initImage;
        public double strength = 0.6;
        public String lora = "";
        public double loraWeight = 0.8;
        /** 可选 ControlNet 控制图与模型（都需要选择才传给引擎）。 */
        public Path controlImage, controlNet;
        public double controlStrength = 0.9;
    }

    public interface Listener {
        void onLog(String line);
        void onProgress(int percent, Path preview);
        void onFinish(List<Path> outputs);
        void onError(String message);
        default void onSeed(long seed) {}
    }

    private static volatile Process process;
    private static final AtomicBoolean running = new AtomicBoolean(false);

    public static boolean isRunning() { return running.get(); }

    public static void stop() {
        Process p = process;
        if (p != null) p.destroyForcibly();
        running.set(false);
    }

    private static String samplerToCli(String s) {
        return switch (s) {
            case "dpm", "dpm_karras" -> "dpm++2m";
            case "dpm_sde", "dpm_sde_karras" -> "dpm++2m_sde";
            case "euler", "euler_karras" -> "euler";
            case "euler_a", "euler_a_karras" -> "euler_a";
            case "lcm" -> "lcm";
            default -> "dpm++2m";
        };
    }

    public static void generate(Request r, Listener l) {
        if (running.get()) { l.onError("已有任务在生成中"); return; }
        if (!AppEnv.engineExists()) { l.onError(AppEnv.engineSearchReport()); return; }
        if (!r.model.ready()) { l.onError("模型未下载：" + r.model.name); return; }
        running.set(true);
        Thread t = new Thread(() -> run(r, l), "sd-engine");
        t.setDaemon(true);
        t.start();
    }

    private static void run(Request r, Listener l) {
        List<Path> outputs = new ArrayList<>();
        try {
            int interval = Math.max(1, Math.min(r.steps, r.steps / 15));
            for (Path old : previews()) Files.deleteIfExists(old);
            int seed = r.seed > 0 ? r.seed : new Random().nextInt(1_000_000_000);
            l.onSeed(seed);
            for (int i = 0; i < Math.max(1, r.count); i++) {
                Path out = AppEnv.outputsDir.resolve("NIGTM_" +
                        LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss_SSS")) +
                        "_" + (i + 1) + ".png");
                List<String> cmd = buildCommand(r, out, seed + i, interval);
                ProcessBuilder pb = new ProcessBuilder(cmd);
                pb.directory(AppEnv.engineDir.toFile());
                pb.redirectErrorStream(true);
                Process p = pb.start();
                process = p;
                final int basePct = i * 100 / Math.max(1, r.count);
                Thread watcher = new Thread(() -> watchPreview(r, l, basePct, p), "preview-watch");
                watcher.setDaemon(true);
                watcher.start();
                try (BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = br.readLine()) != null) l.onLog(line);
                }
                int code = p.waitFor();
                watcher.interrupt();
                process = null;
                if (code != 0) {
                    l.onError("引擎退出码 " + code + (outputs.isEmpty() ? "" : "（已完成 " + outputs.size() + " 张）"));
                    return;
                }
                if (!Files.isRegularFile(out)) { l.onError("引擎结束但未生成图片"); return; }
                outputs.add(out);
                l.onProgress((i + 1) * 100 / Math.max(1, r.count), out);
            }
            l.onFinish(outputs);
        } catch (Exception e) {
            if (!running.get()) l.onError("已停止");
            else l.onError(e.getMessage() == null ? e.toString() : e.getMessage());
        } finally {
            running.set(false);
            process = null;
        }
    }


    /** 组装真实 sd-cli 参数，供生成线程与离线自测共用。 */
    public static List<String> buildCommand(Request r, Path out, int seed, int interval) {
        List<String> cmd = new ArrayList<>(List.of(
                AppEnv.sdCli() == null ? "sd-cli.exe" : AppEnv.sdCli().toString(),
                "-m", r.model.localPath().toString(),
                "-p", promptWithLora(r),
                "-n", r.negative == null ? "" : r.negative,
                "--steps", String.valueOf(r.steps),
                "--cfg-scale", String.format(java.util.Locale.ROOT, "%.2f", r.cfg),
                "--width", String.valueOf(r.width),
                "--height", String.valueOf(r.height),
                "--sampling-method", samplerToCli(r.sampler),
                "-t", String.valueOf(Math.max(1, r.threads)),
                "--seed", String.valueOf(seed),
                // stable-diffusion.cpp 的预览方法里 vae 每一步都解码，
                // CPU 上会把出图拖得很慢；proj 不依赖额外 TAESD 模型，
                // 作为实时预览更轻，完成图仍由 VAE 解码。
                "--preview", "proj",
                "--preview-path", AppEnv.tmpDir.resolve("pv_%03d.png").toString(),
                "--preview-interval", String.valueOf(interval),
                "-o", out.toString()));
        if (r.initImage != null) {
            cmd.add("--init-img");
            cmd.add(r.initImage.toString());
            cmd.add("--strength");
            cmd.add(String.format(java.util.Locale.ROOT, "%.2f", Math.max(0.05, Math.min(0.95, r.strength))));
        }
        if (r.lora != null && !r.lora.isBlank()) {
            cmd.add("--lora-model-dir");
            cmd.add(AppEnv.lorasDir.toString());
        }
        if (r.controlImage != null && r.controlNet != null) {
            cmd.add("--control-net");
            cmd.add(r.controlNet.toString());
            cmd.add("--control-image");
            cmd.add(r.controlImage.toString());
            cmd.add("--control-strength");
            cmd.add(String.format(java.util.Locale.ROOT, "%.2f", Math.max(0.05, Math.min(2.0, r.controlStrength))));
        }
        return cmd;
    }

    private static String promptWithLora(Request r) {
        String p = r.prompt == null ? "" : r.prompt.trim();
        if (r.lora != null && !r.lora.isBlank()) {
            String name = Catalog.stripExt(Path.of(r.lora).getFileName().toString());
            p = p + " <lora:" + name + ":" + String.format(java.util.Locale.ROOT, "%.2f",
                    Math.max(0.05, Math.min(1.5, r.loraWeight))) + ">";
        }
        return p;
    }

    private static List<Path> previews() throws IOException {
        List<Path> list = new ArrayList<>();
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(AppEnv.tmpDir, "pv_*.png")) {
            for (Path p : ds) list.add(p);
        }
        return list;
    }

    private static void watchPreview(Request r, Listener l, int basePct, Process p) {
        while (p.isAlive()) {
            try {
                Path newest = null;
                int max = -1;
                try (DirectoryStream<Path> ds = Files.newDirectoryStream(AppEnv.tmpDir, "pv_*.png")) {
                    for (Path f : ds) {
                        String n = f.getFileName().toString().replaceAll("\\D", "");
                        int idx = n.isEmpty() ? 0 : Integer.parseInt(n);
                        if (idx >= max) { max = idx; newest = f; }
                    }
                }
                if (newest != null && max > 0) {
                    int pct = (int) Math.min(99, max * (double) Math.max(1, r.steps / 15) * 100 / r.steps);
                    int global = Math.min(99, basePct + Math.max(1, pct) * (100 / Math.max(1, r.count)) / 100);
                    l.onProgress(global, newest);
                }
                Thread.sleep(400);
            } catch (InterruptedException e) { return; }
            catch (Exception ignored) {}
        }
    }

    public static BufferedImage readPreview(Path p) {
        try { return ImageIO.read(p.toFile()); } catch (Exception e) { return null; }
    }
}

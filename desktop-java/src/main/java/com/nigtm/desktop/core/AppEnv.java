package com.nigtm.desktop.core;

import java.io.*;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/** 运行目录、数据目录与引擎路径解析。 */
public final class AppEnv {
    public static Path appDir;
    public static Path dataDir;
    public static Path engineDir;
    public static Path modelsDir;
    public static Path lorasDir;
    public static Path outputsDir;
    public static Path tmpDir;
    public static Path cacheDir;
    public static String version = "4.1.0-desktop.1";

    public static void init() {
        try {
            Path jar = Path.of(AppEnv.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            appDir = Files.isDirectory(jar) ? jar : jar.getParent();
        } catch (Exception e) {
            appDir = Path.of(System.getProperty("user.dir"));
        }
        String os = System.getProperty("os.name", "").toLowerCase();
        Path home = Path.of(System.getProperty("user.home"));
        if (os.contains("win")) {
            String appdata = System.getenv("APPDATA");
            dataDir = Path.of(appdata != null ? appdata : home.toString(), "NIGTM");
        } else if (os.contains("mac")) {
            dataDir = home.resolve("Library/Application Support/NIGTM");
        } else {
            dataDir = home.resolve(".nigtm");
        }
        engineDir = appDir.resolve("engine");
        if (!Files.isDirectory(engineDir)) {
            Path alt = appDir.getParent() != null ? appDir.getParent().resolve("engine") : engineDir;
            if (Files.isDirectory(alt)) engineDir = alt;
        }
        modelsDir = dataDir.resolve("models");
        lorasDir = dataDir.resolve("loras");
        outputsDir = dataDir.resolve("outputs");
        tmpDir = dataDir.resolve("tmp");
        cacheDir = dataDir.resolve("cache");
        for (Path p : List.of(dataDir, modelsDir, lorasDir, outputsDir, tmpDir, cacheDir)) {
            try { Files.createDirectories(p); } catch (IOException ignored) {}
        }
        Path versionFile = appDir.resolve("version.txt");
        if (Files.exists(versionFile)) {
            try { version = Files.readString(versionFile, StandardCharsets.UTF_8).trim(); } catch (IOException ignored) {}
        }
    }

    public static boolean engineExists() {
        return sdCli() != null;
    }

    /** 安装器/便携版/被安全软件挪走 engine 目录时，按多候选路径找 sd-cli。 */
    public static Path sdCli() {
        String exe = isWindows() ? "sd-cli.exe" : "sd-cli";
        for (Path dir : engineCandidates()) {
            Path p = dir.resolve(exe);
            try {
                if (Files.isRegularFile(p) && Files.size(p) > 512_000L) {
                    engineDir = dir;
                    return p;
                }
            } catch (IOException ignored) {}
        }
        return null;
    }

    public static List<Path> engineCandidates() {
        LinkedHashSet<Path> set = new LinkedHashSet<>();
        set.add(appDir.resolve("engine"));
        set.add(appDir.resolve("bin"));
        set.add(appDir.resolve("engine/Release"));
        set.add(appDir.resolve("resources/engine"));
        set.add(appDir);
        if (appDir.getParent() != null) {
            set.add(appDir.getParent().resolve("engine"));
            set.add(appDir.getParent());
        }
        set.add(dataDir.resolve("engine"));
        return new ArrayList<>(set);
    }

    /** 出错时给用户看真实搜索过的路径，而不是只有一句“引擎缺失”。 */
    public static String engineSearchReport() {
        String exe = isWindows() ? "sd-cli.exe" : "sd-cli";
        StringBuilder sb = new StringBuilder("未找到引擎 ").append(exe).append("。已检查：");
        for (Path dir : engineCandidates()) sb.append("\n  ").append(dir.resolve(exe));
        return sb.toString();
    }

    public static boolean isWindows() { return System.getProperty("os.name", "").toLowerCase().contains("win"); }

    public static void open(Path p) {
        try {
            if (DesktopSupported()) {
                java.awt.Desktop.getDesktop().open(p.toFile());
            }
        } catch (Exception ignored) {}
    }

    private static boolean DesktopSupported() {
        return java.awt.Desktop.isDesktopSupported();
    }
}

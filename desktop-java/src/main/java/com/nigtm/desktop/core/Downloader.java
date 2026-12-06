package com.nigtm.desktop.core;

import java.io.*;
import java.net.URI;
import java.net.http.*;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;

/** 模型下载：HF 官方 / hf-mirror / ModelScope 国内源依次回退，支持断点续传与完整性校验。 */
public final class Downloader {
    public interface Progress { void onProgress(long done, long total, String speed); }
    private static volatile boolean cancelled;
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NORMAL)
            .connectTimeout(Duration.ofSeconds(20)).build();

    public static void cancel() { cancelled = true; }

    public static void download(Catalog.Model m, Progress p) throws Exception {
        cancelled = false;
        Path part = m.localPath().resolveSibling(m.fileName + ".part");
        Files.createDirectories(part.getParent());

        LinkedHashSet<String> urls = new LinkedHashSet<>();
        if (m.hfPath != null && !m.hfPath.isBlank()) {
            urls.add(m.downloadUrl());
            urls.add(m.mirrorUrl());
        }
        if (m.cnUrl != null && !m.cnUrl.isBlank()) urls.add(m.cnUrl);
        if (urls.isEmpty()) throw new IOException("该模型没有配置下载地址");

        Exception last = null;
        String lastUrl = "";
        for (String url : urls) {
            if (cancelled) throw new IOException("已暂停");
            try {
                downloadOne(url, part, m.localPath(), p);
                validate(m, m.localPath());
                return;
            } catch (Exception e) {
                if (cancelled) throw new IOException("已暂停");
                last = e;
                lastUrl = url;
            }
        }
        String msg = last == null ? "网络错误" : (last.getMessage() == null ? last.toString() : last.getMessage());
        throw new IOException("下载失败（" + host(lastUrl) + "）：" + msg, last);
    }

    private static String host(String url) {
        try { return URI.create(url).getHost(); } catch (Exception e) { return "未知源"; }
    }

    private static void downloadOne(String url, Path part, Path target, Progress p) throws Exception {
        long have = Files.isRegularFile(part) ? Files.size(part) : 0;
        HttpRequest.Builder rb = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofHours(2))
                .header("User-Agent", "NIGTM-Desktop/" + AppEnv.version)
                .header("Accept", "*/*");
        if (have > 0) rb.header("Range", "bytes=" + have + "-");
        HttpResponse<InputStream> resp = HTTP.send(rb.GET().build(), HttpResponse.BodyHandlers.ofInputStream());
        int code = resp.statusCode();
        if (code == 416 && have > 0) {
            try (InputStream in = resp.body()) { /* 关闭连接 */ }
            if (validFile(part)) {
                Files.move(part, target, StandardCopyOption.REPLACE_EXISTING);
                if (p != null) p.onProgress(1, 1, "完成");
                return;
            }
            Files.deleteIfExists(part);
            throw new IOException("断点文件损坏，已删除，请重新下载");
        }
        if (code / 100 != 2) {
            try (InputStream in = resp.body()) { /* 关闭连接 */ }
            throw new IOException("HTTP " + code);
        }
        boolean append = code == 206 && have > 0;
        if (!append) have = 0;
        long bodyLen = resp.headers().firstValueAsLong("content-length").orElse(-1);
        long total = bodyLen > 0 ? have + bodyLen : -1;
        try (InputStream in = resp.body();
             OutputStream out = new BufferedOutputStream(Files.newOutputStream(part,
                     append ? StandardOpenOption.APPEND : StandardOpenOption.CREATE,
                     append ? StandardOpenOption.WRITE : StandardOpenOption.TRUNCATE_EXISTING))) {
            byte[] buf = new byte[1 << 16];
            long done = have, t0 = System.currentTimeMillis(), lastTick = 0;
            int n;
            while ((n = in.read(buf)) > 0) {
                if (cancelled) throw new IOException("已暂停");
                out.write(buf, 0, n);
                done += n;
                long now = System.currentTimeMillis();
                if (now - lastTick > 160 && p != null) {
                    lastTick = now;
                    double sec = Math.max(0.001, (now - t0) / 1000.0);
                    double mb = (done - have) / 1048576.0;
                    String speed = String.format(Locale.ROOT, "%.1f MB/s", mb / sec);
                    p.onProgress(done, total, speed);
                }
            }
        }
        if (total > 0 && Files.size(part) < total) throw new IOException("下载不完整");
        if (!validFile(part)) throw new IOException("下载文件校验失败");
        Files.move(part, target, StandardCopyOption.REPLACE_EXISTING);
        if (p != null) p.onProgress(1, 1, "完成");
    }

    /** 至少拦住 HTML 错误页、空文件和截断的 safetensors。 */
    private static boolean validFile(Path p) {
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
        } catch (Exception e) {
            return false;
        }
    }

    private static void validate(Catalog.Model m, Path p) throws IOException {
        if (!validFile(p)) {
            Files.deleteIfExists(p);
            throw new IOException("模型文件不完整或不是有效的 " + m.fileName);
        }
    }
}

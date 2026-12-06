package com.nigtm.desktop.core;

import java.io.*;
import java.net.URI;
import java.net.http.*;
import java.nio.file.*;
import java.time.Duration;

/** 模型下载：HF 官方源失败自动切国内镜像，支持断点续传与进度回调。 */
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
        Exception last = null;
        for (String url : new String[]{m.downloadUrl(), m.mirrorUrl()}) {
            try {
                long have = Files.isRegularFile(part) ? Files.size(part) : 0;
                HttpRequest.Builder rb = HttpRequest.newBuilder(URI.create(url))
                        .timeout(Duration.ofHours(3))
                        .header("User-Agent", "NIGTM-Desktop/" + AppEnv.version)
                        .header("Accept", "*/*");
                if (have > 0) rb.header("Range", "bytes=" + have + "-");
                HttpResponse<InputStream> resp = HTTP.send(rb.GET().build(), HttpResponse.BodyHandlers.ofInputStream());
                int code = resp.statusCode();
                if (code == 416 && have > 0) {
                    Files.move(part, m.localPath(), StandardCopyOption.REPLACE_EXISTING);
                    if (p != null) p.onProgress(1, 1, "完成");
                    return;
                }
                if (code / 100 != 2) throw new IOException("HTTP " + code);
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
                            String speed = String.format(java.util.Locale.ROOT, "%.1f MB/s", mb / sec);
                            p.onProgress(done, total, speed);
                        }
                    }
                }
                if (total > 0 && Files.size(part) < total) throw new IOException("下载不完整");
                Files.move(part, m.localPath(), StandardCopyOption.REPLACE_EXISTING);
                if (p != null) p.onProgress(1, 1, "完成");
                return;
            } catch (Exception e) {
                last = e;
                // 保留 .part，下一次点击下载会从断点继续
            }
        }
        throw last != null ? last : new IOException("下载失败");
    }
}

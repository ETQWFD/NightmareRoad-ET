package com.nigtm.desktop.core;

import java.io.*;
import java.net.*;
import java.net.http.*;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;

/** 模型下载：国内镜像优先 / HF 官方 / ModelScope 依次回退，支持断点续传与完整性校验。 */
public final class Downloader {
    public interface Progress { void onProgress(long done, long total, String speed); }
    private static volatile boolean cancelled;
    // et 4.2.0: 显式接入系统代理（Windows 注册表/环境变量），并固定 HTTP/1.1。
    // JDK HttpClient 默认不走 Windows 系统代理；HTTP/2 在部分公司代理/校园网
    // 下也会握手失败，这正是用户在 Windows 上“一直下载失败”的常见原因。
    private static final HttpClient HTTP = buildClient();

    private static HttpClient buildClient() {
        HttpClient.Builder b = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .followRedirects(HttpClient.Redirect.ALWAYS)
                .connectTimeout(Duration.ofSeconds(20));
        try { b.proxy(ProxySelector.getDefault()); } catch (Exception ignored) {}
        return b.build();
    }

    private static final String UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/124.0 Safari/537.36 NIGTM-Desktop/" + AppEnv.version;

    public static void cancel() { cancelled = true; }

    private static boolean preferChina() {
        String lang = Locale.getDefault().getLanguage();
        String country = Locale.getDefault().getCountry();
        return "zh".equalsIgnoreCase(lang) || "CN".equalsIgnoreCase(country);
    }

    public static void download(Catalog.Model m, Progress p) throws Exception {
        cancelled = false;
        Path part = m.localPath().resolveSibling(m.fileName + ".part");
        Files.createDirectories(part.getParent());

        LinkedHashSet<String> urls = new LinkedHashSet<>();
        String hf = (m.hfPath == null) ? "" : m.hfPath.trim();
        String cn = (m.cnUrl == null) ? "" : m.cnUrl.trim();
        // 国内用户先走镜像，避免 huggingface.co 连接超时后才回退浪费 20 秒甚至被防火墙重置。
        if (preferChina()) {
            if (cn.startsWith("http")) urls.add(cn);
            if (!hf.isEmpty()) urls.add(m.mirrorUrl());
            if (!hf.isEmpty()) urls.add(m.downloadUrl());
        } else {
            if (!hf.isEmpty()) urls.add(m.downloadUrl());
            if (!hf.isEmpty()) urls.add(m.mirrorUrl());
            if (cn.startsWith("http")) urls.add(cn);
        }
        if (urls.isEmpty()) throw new IOException("该模型没有配置下载地址");

        Exception last = null;
        String lastUrl = "";
        boolean firstAttempt = true;
        for (String url : urls) {
            if (cancelled) throw new IOException("已暂停");
            if (!firstAttempt && !resumable(part)) {
                // 上一次源失败留下的 HTML/半截文件不能带进断点续传。
                runCatchingDelete(part);
            }
            firstAttempt = false;
            try {
                runOneWithFallback(url, part, m.localPath(), p, null);
                validate(m, m.localPath());
                return;
            } catch (Exception e) {
                if (cancelled) throw new IOException("已暂停");
                last = e;
                lastUrl = url;
                if (!resumable(part)) runCatchingDelete(part);
            }
        }
        String msg = last == null ? "网络错误" : (last.getMessage() == null ? last.toString() : last.getMessage());
        String hint = preferChina() ? "（已自动尝试国内镜像/官方源，请检查网络或使用“导入本地模型”）" : "";
        throw new IOException("下载失败（" + host(lastUrl) + "）：" + msg + hint, last);
    }

    private static void runCatchingDelete(Path p) {
        try { Files.deleteIfExists(p); } catch (Exception ignored) {}
    }

    /** 优先 JDK HttpClient；失败（代理/TLS/HTTP2 中间盒）时自动用 HttpURLConnection 原生协议重试。 */
    private static void runOneWithFallback(String url, Path part, Path target, Progress p, String apiKey)
            throws Exception {
        Exception first;
        try {
            downloadOne(url, part, target, p, apiKey);
            return;
        } catch (Exception e) {
            if (cancelled) throw new IOException("已暂停");
            first = e;
        }
        // 清掉刚写了一半且不完整的 part（保留仍然可续传的有效前缀）。
        try {
            downloadOneUrlConnection(url, part, target, p, apiKey);
        } catch (Exception second) {
            String a = first.getMessage() == null ? first.toString() : first.getMessage();
            String b = second.getMessage() == null ? second.toString() : second.getMessage();
            throw new IOException("HTTP 客户端失败(" + a + ")，系统代理回退也失败(" + b + ")");
        }
    }

    private static String host(String url) {
        try { return URI.create(url).getHost(); } catch (Exception e) { return "未知源"; }
    }

    private static boolean isOfficialCivitai(String url) {
        String h = host(url).toLowerCase(Locale.ROOT);
        return h.equals("civitai.com") || h.equals("www.civitai.com") || h.equals("api.civitai.com");
    }

    /** 通用模型/ LoRA 下载：给 Civitai 或直链使用，支持断点续传与 safetensors 校验。 */
    public static Path downloadUrl(String url, String desiredName, Path targetDir, String apiKey, Progress p) throws Exception {
        cancelled = false;
        if (url == null || url.isBlank()) throw new IOException("下载地址为空");
        if (!url.startsWith("http://") && !url.startsWith("https://")) throw new IOException("下载地址必须是 http/https");
        Files.createDirectories(targetDir);
        String fn = (desiredName == null ? "" : desiredName).replaceAll("[\\\\/:*?\"<>|\\x00-\\x1f]", "_").trim();
        if (fn.isEmpty()) fn = "NIGTM_model_" + System.currentTimeMillis() + ".safetensors";
        if (!fn.toLowerCase(Locale.ROOT).endsWith(".safetensors") && !fn.toLowerCase(Locale.ROOT).endsWith(".ckpt")
                && !fn.toLowerCase(Locale.ROOT).endsWith(".gguf") && !fn.toLowerCase(Locale.ROOT).endsWith(".pt"))
            fn += ".safetensors";
        Path target = targetDir.resolve(fn);
        if (Files.exists(target)) {
            String base = Catalog.stripExt(fn), ext = fn.substring(base.length());
            target = targetDir.resolve(base + "_" + (System.currentTimeMillis() % 100000) + ext);
        }
        Path part = target.resolveSibling(target.getFileName().toString() + ".part");
        if (!resumable(part)) runCatchingDelete(part);
        String key = isOfficialCivitai(url) ? apiKey : null;
        runOneWithFallback(url, part, target, p, key);
        if (!validFile(target)) {
            Files.deleteIfExists(target);
            runCatchingDelete(part);
            throw new IOException("下载文件不是有效模型（可能被截断或返回了网页）");
        }
        return target;
    }

    private static void downloadOne(String url, Path part, Path target, Progress p, String apiKey) throws Exception {
        long have = Files.isRegularFile(part) ? Files.size(part) : 0;
        HttpRequest.Builder rb = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofHours(2))
                .header("User-Agent", UA)
                .header("Accept", "*/*");
        if (apiKey != null && !apiKey.isBlank() && isOfficialCivitai(url))
            rb.header("Authorization", "Bearer " + apiKey.trim());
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
        long written;
        try (InputStream in = resp.body();
             OutputStream out = new BufferedOutputStream(Files.newOutputStream(part,
                     append ? StandardOpenOption.APPEND : StandardOpenOption.CREATE,
                     append ? StandardOpenOption.WRITE : StandardOpenOption.TRUNCATE_EXISTING))) {
            written = copyWithProgress(in, out, have, total, p);
        }
        if (total > 0 && written < total) throw new IOException("下载不完整");
        if (!validFile(part)) {
            runCatchingDelete(part);
            throw new IOException("下载文件校验失败（可能是网页/截断文件，已清理以便重试）");
        }
        Files.move(part, target, StandardCopyOption.REPLACE_EXISTING);
        if (p != null) p.onProgress(1, 1, "完成");
    }

    private static long copyWithProgress(InputStream in, OutputStream out, long have, long total, Progress p)
            throws IOException {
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
        return done;
    }

    /**
     * Java 原生 HttpURLConnection 回退：它遵循 Windows/macOS 系统代理与 PAC，
     * 兼容只支持 HTTP/1.1 的代理和部分老 TLS 服务器。手动处理跨主机 30x 重定向，
     * 并在每条请求里保留 Range 以便断点续传。
     */
    private static void downloadOneUrlConnection(String url, Path part, Path target, Progress p, String apiKey)
            throws Exception {
        long have = Files.isRegularFile(part) ? Files.size(part) : 0;
        URL current = new URL(url);
        HttpURLConnection conn = null;
        int code = 0;
        for (int redirects = 0; redirects < 8; redirects++) {
            Proxy proxy = null;
            try {
                ProxySelector ps = ProxySelector.getDefault();
                if (ps != null) {
                    List<Proxy> psList = ps.select(current.toURI());
                    if (psList != null && !psList.isEmpty()) proxy = psList.get(0);
                }
            } catch (Exception ignored) {}
            conn = (HttpURLConnection) (proxy != null && !proxy.type().equals(Proxy.Type.DIRECT)
                    ? current.openConnection(proxy) : current.openConnection());
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(20_000);
            conn.setReadTimeout(90_000);
            conn.setRequestProperty("User-Agent", UA);
            conn.setRequestProperty("Accept", "*/*");
            String curStr = current.toString();
            if (apiKey != null && !apiKey.isBlank() && isOfficialCivitai(curStr))
                conn.setRequestProperty("Authorization", "Bearer " + apiKey.trim());
            if (have > 0) conn.setRequestProperty("Range", "bytes=" + have + "-");
            conn.connect();
            code = conn.getResponseCode();
            if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                String loc = conn.getHeaderField("Location");
                conn.disconnect();
                if (loc == null || loc.isBlank()) throw new IOException("HTTP " + code + " 缺少重定向地址");
                current = new URL(current, loc);
                continue;
            }
            break;
        }
        if (conn == null) throw new IOException("无法建立连接");
        if (code == 416 && have > 0) {
            try { conn.disconnect(); } catch (Exception ignored) {}
            if (validFile(part)) {
                Files.move(part, target, StandardCopyOption.REPLACE_EXISTING);
                if (p != null) p.onProgress(1, 1, "完成");
                return;
            }
            Files.deleteIfExists(part);
            throw new IOException("断点文件损坏，已删除，请重新下载");
        }
        if (code / 100 != 2) {
            try { conn.disconnect(); } catch (Exception ignored) {}
            throw new IOException("HTTP " + code);
        }
        boolean append = code == 206 && have > 0;
        if (!append) have = 0;
        long bodyLen = conn.getContentLengthLong();
        long total = bodyLen > 0 ? have + bodyLen : -1;
        long written;
        try (InputStream in = conn.getInputStream();
             OutputStream out = new BufferedOutputStream(Files.newOutputStream(part,
                     append ? StandardOpenOption.APPEND : StandardOpenOption.CREATE,
                     append ? StandardOpenOption.WRITE : StandardOpenOption.TRUNCATE_EXISTING))) {
            written = copyWithProgress(in, out, have, total, p);
        } finally {
            try { conn.disconnect(); } catch (Exception ignored) {}
        }
        if (total > 0 && written < total) throw new IOException("下载不完整");
        if (!validFile(part)) {
            runCatchingDelete(part);
            throw new IOException("下载文件校验失败（可能是网页/截断文件，已清理以便重试）");
        }
        Files.move(part, target, StandardCopyOption.REPLACE_EXISTING);
        if (p != null) p.onProgress(1, 1, "完成");
    }

    /** part 文件是否可以作为断点前缀继续下载（空文件可以；HTML/垃圾文件不行）。 */
    private static boolean resumable(Path part) {
        try {
            if (!Files.isRegularFile(part)) return true;
            long sz = Files.size(part);
            if (sz == 0) return true;
            if (sz < 8) return false;
            byte[] b = new byte[8];
            try (InputStream in = Files.newInputStream(part)) {
                if (in.read(b) != 8) return false;
            }
            long header = 0;
            for (int i = 0; i < 8; i++) header |= (b[i] & 0xffL) << (8 * i);
            String name = part.getFileName().toString().toLowerCase(Locale.ROOT);
            if (name.endsWith(".part")) {
                // 常见格式：safetensors 头长度 + '{'；GGUF 魔数；zip (ckpt/zip)；pickle 0x80。
                if (header > 2 && header < 128L * 1024 * 1024) {
                    byte[] one = new byte[1];
                    try (InputStream in = Files.newInputStream(part)) {
                        long skip = 8;
                        while (skip > 0) { long s = in.skip(skip); if (s <= 0) break; skip -= s; }
                        if (in.read(one) == 1 && one[0] == '{') return true;
                    }
                }
                // 头部只读了 8 字节时不能判断 -> 只要不是明显的 HTML/文本就保留。
                String first = new String(b, java.nio.charset.StandardCharsets.ISO_8859_1);
                if (first.startsWith("<") || first.startsWith("{") || first.startsWith("[")) return false;
                return true;
            }
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /** 至少拦住 HTML 错误页、空文件和截断的 safetensors。 */
    private static boolean validFile(Path p) {
        try {
            long sz = Files.size(p);
            if (sz < 1024 * 1024) return false;
            String name = p.getFileName().toString().toLowerCase(Locale.ROOT);
            if (name.endsWith(".safetensors")) {
                byte[] b = new byte[9];
                try (InputStream in = Files.newInputStream(p)) {
                    if (in.read(b) != 9) return false;
                }
                long header = 0;
                for (int i = 0; i < 8; i++) header |= (b[i] & 0xffL) << (8 * i);
                return header > 2 && header < 128L * 1024 * 1024 && header + 8 < sz && b[8] == '{';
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

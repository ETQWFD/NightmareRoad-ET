package com.nigtm.desktop.core;

import java.io.*;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;

/** 公告、桌面更新检查与 Civitai 在线模型接口（与手机版相同的镜像/鉴权规则）。 */
public final class RemoteExtras {
    public static final String DEFAULT_CIVITAI_BASE = "https://xget.xi-xu.me/civitai";
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NORMAL)
            .connectTimeout(Duration.ofSeconds(9)).build();
    private static volatile String lastGoodCivitai;

    public static final class Announcement {
        public String title, content;
        public long ts;
    }

    public static final class UpdateInfo {
        public int versionCode;
        public String version = "", url = "", notes = "";
    }

    public static final class CivitaiFile {
        public String name = "", type = "", downloadUrl = "", baseModel = "";
        public long sizeKb;
        public long versionId;
    }

    public static String get(String url, int timeoutSeconds) throws Exception {
        HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(timeoutSeconds))
                .header("User-Agent", "NIGTM-Desktop/" + AppEnv.version)
                .header("Accept", "*/*").GET().build();
        HttpResponse<String> r = HTTP.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (r.statusCode() / 100 != 2) throw new IOException("HTTP " + r.statusCode());
        return r.body();
    }

    private static String firstNonBlank(String[] urls, int timeoutSeconds) {
        for (String u : urls) {
            try {
                String t = get(u, timeoutSeconds);
                if (t != null && !t.isBlank()) return t;
            } catch (Exception ignored) {}
        }
        return null;
    }

    public static UpdateInfo checkUpdate() throws Exception {
        String text = firstNonBlank(new String[]{
                "https://cdn.jsdelivr.net/gh/ETQWFD/NightmareRoad-ET@main/docs/desktop-update.json?ts=" + System.currentTimeMillis(),
                "https://raw.githubusercontent.com/ETQWFD/NightmareRoad-ET/main/docs/desktop-update.json?ts=" + System.currentTimeMillis(),
                "https://etc.tw.kg/desktop-update.json?ts=" + System.currentTimeMillis()
        }, 8);
        if (text == null) throw new IOException("无法连接更新服务器");
        Map<String, Object> m = Json.obj(Json.parse(text));
        UpdateInfo u = new UpdateInfo();
        u.versionCode = Json.num(m.get("versionCode"), 0);
        u.version = Json.str(m.get("version"), "");
        u.url = Json.str(m.get("url"), "");
        u.notes = Json.str(m.get("notes"), "");
        return u;
    }

    public static Announcement latestAnnouncement() throws Exception {
        String indexText = firstNonBlank(new String[]{
                "https://cdn.jsdelivr.net/gh/ETQWFD/NightmareRoad-ET-ratings@main/announcements/index.json?ts=" + System.currentTimeMillis(),
                "https://raw.githubusercontent.com/ETQWFD/NightmareRoad-ET-ratings/main/announcements/index.json?ts=" + System.currentTimeMillis()
        }, 8);
        if (indexText == null) throw new IOException("无法连接公告服务器");
        List<Object> files = Json.arr(Json.obj(Json.parse(indexText)).get("files"));
        if (files.isEmpty()) throw new IOException("公告列表为空");
        String fn = String.valueOf(files.get(0));
        String body = firstNonBlank(new String[]{
                "https://cdn.jsdelivr.net/gh/ETQWFD/NightmareRoad-ET-ratings@main/announcements/" + fn,
                "https://raw.githubusercontent.com/ETQWFD/NightmareRoad-ET-ratings/main/announcements/" + fn
        }, 10);
        if (body == null) throw new IOException("公告内容加载失败");
        Map<String, Object> m = Json.obj(Json.parse(body));
        Announcement a = new Announcement();
        a.title = Json.str(m.get("title"), "公告");
        a.content = Json.str(m.get("content"), Json.str(m.get("text"), ""));
        a.ts = (long) dbl(m.get("ts"), 0);
        return a;
    }

    public static String civitaiBase() {
        String b = Prefs.get("civitai_base", DEFAULT_CIVITAI_BASE);
        if (b == null || b.isBlank()) b = DEFAULT_CIVITAI_BASE;
        return b.trim().replaceAll("/+$", "");
    }

    public static String civitaiKey() { return Prefs.get("civitai_key", ""); }

    /** 从 Civitai 版本 API 读取主文件信息；接口失败自动切镜像。 */
    public static CivitaiFile civitaiVersion(long versionId) throws Exception {
        String configured = civitaiBase();
        LinkedHashSet<String> bases = new LinkedHashSet<>();
        if (lastGoodCivitai != null) bases.add(lastGoodCivitai);
        bases.add(configured);
        bases.add(DEFAULT_CIVITAI_BASE);
        bases.add("https://civitai.work");
        bases.add("https://civitai.com");
        String key = civitaiKey();
        int lastCode = 0;
        for (String base : bases) {
            String url = base.replaceAll("/+$", "") + "/api/v1/model-versions/" + versionId;
            try {
                HttpRequest.Builder rb = HttpRequest.newBuilder(URI.create(url))
                        .timeout(Duration.ofSeconds(14))
                        .header("User-Agent", "NIGTM-Desktop/" + AppEnv.version)
                        .header("Accept", "application/json");
                if (isOfficial(base) && !key.isBlank()) rb.header("Authorization", "Bearer " + key);
                HttpResponse<String> r = HTTP.send(rb.GET().build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                lastCode = r.statusCode();
                if (lastCode == 401 || lastCode == 403) throw new IOException("HTTP " + lastCode + "，请检查 Civitai API Key");
                if (lastCode == 429) { Thread.sleep(700); continue; }
                if (lastCode / 100 != 2) continue;
                Map<String, Object> root = Json.obj(Json.parse(r.body()));
                List<Object> files = Json.arr(root.get("files"));
                Map<String, Object> pick = null;
                for (Object o : files) {
                    Map<String, Object> f = Json.obj(o);
                    String n = Json.str(f.get("name"), "").toLowerCase(Locale.ROOT);
                    String type = Json.str(f.get("type"), "");
                    if (n.endsWith(".safetensors") && !type.equalsIgnoreCase("VAE")
                            && !type.equalsIgnoreCase("Text Encoder") && !type.equalsIgnoreCase("Training Data")) {
                        if (pick == null || n.contains("fp16") || isTrue(f.get("primary"))) pick = f;
                    }
                }
                if (pick == null && !files.isEmpty()) pick = Json.obj(files.get(0));
                if (pick == null) throw new IOException("该版本没有可下载的文件");
                CivitaiFile out = new CivitaiFile();
                out.name = Json.str(pick.get("name"), "civitai_" + versionId + ".safetensors");
                out.type = Json.str(pick.get("type"), "Model");
                out.sizeKb = (long) dbl(pick.get("sizeKB"), dbl(pick.get("sizeKb"), 0));
                out.downloadUrl = Json.str(pick.get("downloadUrl"), "");
                out.baseModel = Json.str(root.get("baseModel"), "");
                out.versionId = versionId;
                lastGoodCivitai = base;
                return out;
            } catch (Exception e) {
                if (e.getMessage() != null && e.getMessage().startsWith("HTTP 401")) throw e;
            }
        }
        throw new IOException(lastCode > 0 ? "Civitai 接口 HTTP " + lastCode : "无法连接 Civitai");
    }

    /** 与手机版 et.283 一致：1 字节 Range 预探测，401/429 跳过换源；API Key 只发官方域。 */
    public static CivitaiFile resolveCivitaiDownload(long versionId) throws Exception {
        CivitaiFile info = civitaiVersion(versionId);
        LinkedHashSet<String> bases = new LinkedHashSet<>();
        if (lastGoodCivitai != null) bases.add(lastGoodCivitai);
        bases.add(civitaiBase());
        bases.add(DEFAULT_CIVITAI_BASE);
        bases.add("https://civitai.work");
        bases.add("https://civitai.com");
        String key = civitaiKey();
        int lastCode = 0, saw401 = 0, saw429 = 0;
        for (String base : bases) {
            String candidate = base.replaceAll("/+$", "") + "/api/download/models/" + versionId;
            try {
                HttpRequest.Builder rb = HttpRequest.newBuilder(URI.create(candidate))
                        .timeout(Duration.ofSeconds(14))
                        .header("User-Agent", "NIGTM-Desktop/" + AppEnv.version)
                        .header("Accept", "*/*")
                        .header("Range", "bytes=0-0");
                if (isOfficial(candidate) && !key.isBlank()) rb.header("Authorization", "Bearer " + key);
                HttpResponse<InputStream> r = HTTP.send(rb.GET().build(), HttpResponse.BodyHandlers.ofInputStream());
                lastCode = r.statusCode();
                try (InputStream in = r.body()) { /* just probe */ }
                if (lastCode == 401 || lastCode == 403) { saw401++; continue; }
                if (lastCode == 429) { saw429++; Thread.sleep(900); continue; }
                if (lastCode / 100 != 2) continue;
                URI fin = r.uri();
                String finalUrl = fin != null && (fin.getScheme().equals("http") || fin.getScheme().equals("https"))
                        ? fin.toString() : candidate;
                info.downloadUrl = finalUrl;
                lastGoodCivitai = base;
                return info;
            } catch (Exception ignored) {}
        }
        if (saw401 > 0) throw new IOException("HTTP 401/403：请填写有效的 Civitai API Key");
        if (saw429 > 0) throw new IOException("HTTP 429：下载源限流，请稍后重试");
        throw new IOException(lastCode > 0 ? "下载源不可用（HTTP " + lastCode + "）" : "无法连接下载源");
    }

    public static boolean isOfficial(String url) {
        try {
            String h = URI.create(url).getHost().toLowerCase(Locale.ROOT);
            return h.equals("civitai.com") || h.equals("www.civitai.com") || h.equals("api.civitai.com");
        } catch (Exception e) { return false; }
    }

    private static boolean isTrue(Object o) { return Boolean.TRUE.equals(o) || "true".equalsIgnoreCase(String.valueOf(o)); }
    private static double dbl(Object o, double def) {
        if (o instanceof Number n) return n.doubleValue();
        try { return Double.parseDouble(String.valueOf(o)); } catch (Exception e) { return def; }
    }
}
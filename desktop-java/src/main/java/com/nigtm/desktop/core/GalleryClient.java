package com.nigtm.desktop.core;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.*;
import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;

/** 图片社区：一次 index.json 取全量 + 缩略图懒加载，镜像链与手机版一致。 */
public final class GalleryClient {
    public static final class Item {
        public String name, author = "?", title = "";
        public int price, favorites, downloads;
        public long ts;
        public List<String> pngs = new ArrayList<>(), thumbs = new ArrayList<>();
        public String stem() { return name.replaceAll("\\.png$", ""); }
    }

    private static final String[] OLD = {
            "https://gh-proxy.com/https://raw.githubusercontent.com/ETQWFD/NightmareRoad-ET-Gallery/main",
            "https://ghfast.top/https://raw.githubusercontent.com/ETQWFD/NightmareRoad-ET-Gallery/main",
            "https://cdn.jsdelivr.net/gh/ETQWFD/NightmareRoad-ET-Gallery@main",
            "https://raw.githubusercontent.com/ETQWFD/NightmareRoad-ET-Gallery/main",
    };
    private static final String[] NEW = {
            "https://gh-proxy.com/https://raw.githubusercontent.com/ETQWFD/NightmareRoad-ET/main/gallery",
            "https://ghfast.top/https://raw.githubusercontent.com/ETQWFD/NightmareRoad-ET/main/gallery",
            "https://cdn.jsdelivr.net/gh/ETQWFD/NightmareRoad-ET@main/gallery",
            "https://raw.githubusercontent.com/ETQWFD/NightmareRoad-ET/main/gallery",
    };

    private static final HttpClient HTTP = HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NORMAL)
            .connectTimeout(Duration.ofSeconds(6)).build();

    private static List<Item> cache;
    private static long cacheAt;

    public static List<Item> cached() { return cache; }

    public static List<Item> list(boolean force) throws Exception {
        if (!force && cache != null && System.currentTimeMillis() - cacheAt < 60_000) return cache;
        String text = getFirst(urlsFor("png/index.json"));
        Map<String, Map<String, Object>> stats = stats();
        List<Item> items = new ArrayList<>();
        if (text != null) {
            Map<String, Object> root = Json.obj(Json.parse(text));
            for (Object o : Json.arr(root.get("items"))) {
                Map<String, Object> m = Json.obj(o);
                String path = Json.str(m.get("path"), "");
                if (!path.endsWith(".png")) continue;
                Item it = new Item();
                it.name = path.replaceFirst("^png/", "");
                it.author = Json.str(m.get("author"), "?");
                it.title = Json.str(m.get("name"), "");
                it.price = Json.num(m.get("price"), 0);
                it.ts = (long) Double.parseDouble(String.valueOf(m.getOrDefault("ts", 0)));
                String stem = it.stem();
                it.pngs = urlsFor("png/" + it.name);
                it.thumbs = thumbUrls(stem);
                Map<String, Object> st = stats.get(statKey(path));
                if (st != null) {
                    it.favorites = Json.num(st.get("favoriteCount"), 0);
                    it.downloads = Json.num(st.get("totalDownloads"), 0);
                }
                items.add(it);
            }
        }
        items.sort((a, b) -> Long.compare(b.ts, a.ts));
        cache = items;
        cacheAt = System.currentTimeMillis();
        return items;
    }

    private static Map<String, Map<String, Object>> stats() {
        Map<String, Map<String, Object>> out = new HashMap<>();
        try {
            String t = getFirst(urlsFor("stats/index.json"));
            if (t == null) return out;
            Map<String, Object> imgs = Json.obj(Json.obj(Json.parse(t)).get("images"));
            for (Map.Entry<String, Object> e : imgs.entrySet()) out.put(e.getKey(), Json.obj(e.getValue()));
        } catch (Exception ignored) {}
        return out;
    }

    private static String statKey(String name) {
        return name.replaceAll("\\.png$", "").replace('/', '_');
    }

    private static List<String> urlsFor(String rel) {
        List<String> l = new ArrayList<>();
        for (String b : OLD) l.add(b + "/" + rel);
        for (String b : NEW) l.add(b + "/" + rel);
        return l;
    }

    private static List<String> thumbUrls(String stem) {
        List<String> l = new ArrayList<>();
        // 768px 清晰缩略图优先；旧 256px 图兜底。
        for (String b : OLD) l.add(b + "/thumb2/" + stem + ".jpg");
        for (String b : OLD) l.add(b + "/thumb/" + stem + ".jpg");
        for (String b : NEW) l.add(b + "/thumb/" + stem + ".jpg");
        return l;
    }

    public static String getFirst(List<String> urls) {
        long deadline = System.currentTimeMillis() + 8000;
        for (String u : urls) {
            if (System.currentTimeMillis() > deadline) break;
            try {
                HttpRequest req = HttpRequest.newBuilder(URI.create(u))
                        .timeout(Duration.ofSeconds(5))
                        .header("User-Agent", "NIGTM-Desktop/" + AppEnv.version).GET().build();
                HttpResponse<String> r = HTTP.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                if (r.statusCode() / 100 == 2 && !r.body().isBlank()) return r.body();
            } catch (Exception ignored) {}
        }
        return null;
    }

    public static BufferedImage image(List<String> urls) {
        return image(urls, 20);
    }

    /** 共享总 deadline，避免 12 个镜像各等 20 秒把预览拖到几分钟。 */
    public static BufferedImage image(List<String> urls, int totalSeconds) {
        long deadline = System.currentTimeMillis() + totalSeconds * 1000L;
        for (String u : urls) {
            long left = deadline - System.currentTimeMillis();
            if (left < 800) break;
            try {
                long timeout = Math.min(left, 7000);
                HttpRequest req = HttpRequest.newBuilder(URI.create(u))
                        .timeout(Duration.ofMillis(timeout))
                        .header("User-Agent", "NIGTM-Desktop/" + AppEnv.version)
                        .header("Accept", "image/*").GET().build();
                HttpResponse<InputStream> r = HTTP.send(req, HttpResponse.BodyHandlers.ofInputStream());
                if (r.statusCode() / 100 == 2) {
                    try (InputStream in = r.body()) {
                        BufferedImage img = ImageIO.read(in);
                        if (img != null) return img;
                    }
                } else {
                    try (InputStream in = r.body()) { }
                }
            } catch (Exception ignored) {}
        }
        return null;
    }
}

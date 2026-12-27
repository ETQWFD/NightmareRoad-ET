package com.nigtm.desktop.core;

import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/** 轻量键值配置，存 %APPDATA%/NIGTM/config.json。 */
public final class Prefs {
    private static final Map<String, Object> map = new LinkedHashMap<>();
    private static Path file;

    public static void load() {
        file = AppEnv.dataDir.resolve("config.json");
        if (Files.exists(file)) {
            try {
                Object o = Json.parse(Files.readString(file, StandardCharsets.UTF_8));
                map.putAll(Json.obj(o));
            } catch (Exception ignored) {}
        }
    }

    public static String get(String k, String def) {
        Object v = map.get(k);
        return v == null ? def : String.valueOf(v);
    }

    public static int getInt(String k, int def) {
        Object v = map.get(k);
        return v instanceof Number n ? n.intValue() : def;
    }

    public static boolean getBool(String k, boolean def) {
        Object v = map.get(k);
        return v instanceof Boolean b ? b : def;
    }

    public static void put(String k, Object v) {
        map.put(k, v);
        save();
    }

    public static void remove(String k) {
        if (map.remove(k) != null) save();
    }

    public static Map<String, Object> all() { return Collections.unmodifiableMap(map); }

    public static synchronized void save() {
        try {
            StringBuilder b = new StringBuilder("{\n");
            int n = 0;
            for (Map.Entry<String, Object> e : map.entrySet()) {
                if (n++ > 0) b.append(",\n");
                b.append("  ").append(Json.esc(e.getKey())).append(": ");
                Object v = e.getValue();
                if (v instanceof Number || v instanceof Boolean) b.append(v);
                else b.append(Json.esc(String.valueOf(v)));
            }
            b.append("\n}\n");
            Files.writeString(file, b.toString(), StandardCharsets.UTF_8);
        } catch (Exception ignored) {}
    }
}

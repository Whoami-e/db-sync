package com.example.sync.core;

import java.time.LocalDate;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 任务参数（{@code sync.tasks.<id>.params}）的读取工具。
 *
 * <p>参数是<b>自由形态</b>的 Map，框架不解释业务含义，只提供几个通用读取方法。
 * Job 想用哪些键、怎么解释，完全由 Job 自己决定（例如 targetDate / startDate / endDate /
 * tableName / batchSize ...）。
 *
 * <p>日期类参数统一支持这些写法：
 * <ul>
 *   <li>{@code 2026-11-20} —— 固定日期</li>
 *   <li>{@code T} / {@code today} —— 今天</li>
 *   <li>{@code T-1} / {@code T-3} / {@code T+1} —— 相对今天</li>
 *   <li>{@code yesterday} —— 等价 T-1</li>
 * </ul>
 */
public final class TaskParams {

    /** 约定：目标业务日期的参数名。要不要用这个键，由 Job 决定 */
    public static final String TARGET_DATE = "targetDate";

    private TaskParams() {
    }

    /** 取字符串参数；不存在返回 null */
    public static String str(Map<String, Object> params, String key) {
        Object v = params == null ? null : params.get(key);
        return v == null ? null : v.toString().trim();
    }

    /** 取整数参数；不存在返回 default */
    public static int intVal(Map<String, Object> params, String key, int defaultValue) {
        String s = str(params, key);
        if (s == null || s.isEmpty()) {
            return defaultValue;
        }
        return Integer.parseInt(s);
    }

    /** 取布尔参数；不存在返回 default */
    public static boolean bool(Map<String, Object> params, String key, boolean defaultValue) {
        String s = str(params, key);
        if (s == null || s.isEmpty()) {
            return defaultValue;
        }
        return Boolean.parseBoolean(s);
    }

    /**
     * 取日期参数。不存在或为空返回 null，由 Job 决定"没有日期该怎么办"。
     *
     * @throws IllegalArgumentException 写法不合法时抛出，提示支持的格式
     */
    public static LocalDate date(Map<String, Object> params, String key) {
        return resolveDate(str(params, key), key);
    }

    /** 解析日期写法（见类注释） */
    public static LocalDate resolveDate(String raw, String key) {
        if (raw == null) {
            return null;
        }
        String s = raw.trim();
        if (s.isEmpty()) {
            return null;
        }
        String upper = s.toUpperCase();
        if ("T".equals(upper) || "TODAY".equals(upper)) {
            return LocalDate.now();
        }
        if ("YESTERDAY".equals(upper)) {
            return LocalDate.now().minusDays(1);
        }
        if (upper.startsWith("T-") || upper.startsWith("T+")) {
            int days = Integer.parseInt(upper.substring(2));
            return upper.charAt(1) == '-' ? LocalDate.now().minusDays(days) : LocalDate.now().plusDays(days);
        }
        try {
            return LocalDate.parse(s);
        } catch (Exception e) {
            throw new IllegalArgumentException("参数 " + key + " 的日期写法不支持: [" + raw
                    + "]，可用：2026-11-20 / T / T-1 / T+1 / yesterday");
        }
    }

    /** 参数转成一行日志，例如 targetDate=2026-11-20 */
    public static String describe(Map<String, Object> params) {
        if (params == null || params.isEmpty()) {
            return "{}";
        }
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, Object> e : params.entrySet()) {
            if (sb.length() > 0) {
                sb.append(", ");
            }
            sb.append(e.getKey()).append('=').append(e.getValue());
        }
        return sb.toString();
    }

    /** 规范化：按插入顺序复制并只读，避免 Job 之间互相改参数 */
    public static Map<String, Object> copyOf(Map<String, Object> params) {
        if (params == null || params.isEmpty()) {
            return Collections.emptyMap();
        }
        return Collections.unmodifiableMap(new LinkedHashMap<String, Object>(params));
    }
}

package com.campus.bounty.common;

/**
 * LIKE 模式构造。
 *
 * <p>用户输入的关键词直接拼进 {@code %...%} 会让 {@code %} 变成「匹配一切」——
 * 一个只想搜「折扣50%」的人会拿到全站结果。转义字符选 {@code !} 而不是反斜杠：
 * 反斜杠在 Java 字符串、HQL 与 MySQL 三层里各要转一次，出错时表现是「搜不到」，
 * 而不是报错，很难定位。
 */
public final class LikePattern {
    /** 与 SQL 里 {@code escape '!'} 必须一致 */
    public static final char ESCAPE = '!';

    private LikePattern() {
    }

    /** @return {@code %escaped%}；输入为 null 或空白时返回 null（表示不过滤） */
    public static String contains(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return "%" + escape(raw.trim()) + "%";
    }

    /**
     * 逗号分隔字段里「某一个元素等于该值」的模式。
     *
     * <p>配合 SQL 里的 {@code concat(',', concat(tags, ',')) like :pattern escape '!'}：
     * 列被补成 {@code ,学习,考研,}，模式 {@code %,考研,%} 就只命中整词，
     * 不会像 {@code %考研%} 那样把「考研二战」也算进来。
     *
     * @return 空串表示不过滤（而不是 null——SQL 里拿 null 做判等很容易写成永假）
     */
    public static String token(String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        return "%," + escape(raw.trim()) + ",%";
    }

    private static String escape(String raw) {
        return raw.replace("!", "!!")
                .replace("%", "!%")
                .replace("_", "!_");
    }
}

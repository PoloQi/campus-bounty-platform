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
        String escaped = raw.trim()
                .replace("!", "!!")
                .replace("%", "!%")
                .replace("_", "!_");
        return "%" + escaped + "%";
    }
}

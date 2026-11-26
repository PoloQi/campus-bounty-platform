package com.campus.bounty.support;

import jakarta.persistence.Column;
import org.junit.jupiter.api.Assertions;

import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 迁移脚本断言工具。
 *
 * <p>H2 的 create-drop 会照着实体建表，所以「实体列名写错了」在测试里永远发现不了，
 * 一到生产 {@code ddl-auto=validate} 才炸在启动阶段。S5 把这套读脚本的断言写在
 * {@code MigrationContractTest} 里，S6 也要用，就提到这里共用——否则两个测试类各写一份
 * 反射推导，改命名规则时必然只改一处。
 */
public final class MigrationSqlAssert {
    private static final Pattern CREATE_TABLE =
            Pattern.compile("(?i)CREATE\\s+TABLE\\s+(?:IF\\s+NOT\\s+EXISTS\\s+)?`?(\\w+)`?");

    private MigrationSqlAssert() {
    }

    public static String read(Path path) throws IOException {
        Assertions.assertTrue(Files.exists(path), "找不到迁移脚本：" + path.toAbsolutePath());
        return Files.readString(path, StandardCharsets.UTF_8);
    }

    /** 实体声明的每一列都要在脚本里出现 */
    public static void assertColumnsMatch(Class<?> entity, String sql) {
        Set<String> columns = declaredColumns(entity);
        Assertions.assertTrue(!columns.isEmpty(), entity.getSimpleName() + " 没有解析到任何列");
        Set<String> missing = new LinkedHashSet<>(columns);
        missing.removeIf(name -> containsColumn(sql, name));
        Assertions.assertTrue(missing.isEmpty(),
                entity.getSimpleName() + " 声明的列在迁移脚本里找不到：" + missing);
    }

    public static void assertColumnsCovered(Class<?> entity, List<String> expected, String sql) {
        Set<String> declared = declaredColumns(entity);
        for (String name : expected) {
            Assertions.assertTrue(declared.contains(name),
                    entity.getSimpleName() + " 没有声明列 " + name + "，实体与脚本已经脱节");
            Assertions.assertTrue(containsColumn(sql, name), "迁移脚本缺少列 " + name);
        }
    }

    /** 脚本里被 CREATE 出来的表名，供回滚脚本对照 */
    public static Set<String> createdTables(String sql) {
        Set<String> names = new LinkedHashSet<>();
        Matcher matcher = CREATE_TABLE.matcher(sql);
        while (matcher.find()) {
            names.add(matcher.group(1));
        }
        return names;
    }

    public static Set<String> declaredColumns(Class<?> entity) {
        Set<String> names = new LinkedHashSet<>();
        for (Field field : entity.getDeclaredFields()) {
            Column column = field.getAnnotation(Column.class);
            if (column == null) {
                continue;
            }
            // 不写 name 时 Hibernate 走 Spring 的驼峰转下划线命名，这里按同一规则推导
            names.add(column.name().isBlank() ? snake(field.getName()) : column.name());
        }
        return names;
    }

    public static boolean containsColumn(String sql, String name) {
        return Pattern.compile("(?i)\\b" + Pattern.quote(name) + "\\b").matcher(sql).find();
    }

    private static String snake(String field) {
        StringBuilder text = new StringBuilder();
        for (int index = 0; index < field.length(); index++) {
            char ch = field.charAt(index);
            if (Character.isUpperCase(ch)) {
                text.append('_').append(Character.toLowerCase(ch));
            } else {
                text.append(ch);
            }
        }
        return text.toString();
    }
}

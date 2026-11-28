package com.campus.bounty.config;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 配置守卫：生产环境的凭证只能从外部注入。
 *
 * <p>口径是「只管 prod profile」——{@code application.yml} 里保留开发库死值是刻意的，
 * 为的是 clone 下来不配环境变量也能跑演示；真正的部署形态是 {@code application-prod.yml}
 * + 环境注入。把默认文件也一起外部化反而会让本地开发每次都要先造 .env。
 */
class ConfigurationSecurityTest {
    private static final Path RESOURCES = Path.of("src/main/resources");
    private static final Path COMPOSE = Path.of("../compose.yaml");

    @Test
    void production_profile_supplies_credentials_externally() throws IOException {
        String production = Files.readString(RESOURCES.resolve("application-prod.yml"));

        assertTrue(production.contains("url: ${DB_URL}"));
        assertTrue(production.contains("username: ${DB_USERNAME}"));
        assertTrue(production.contains("password: ${DB_PASSWORD}"));
        assertTrue(production.contains("secret: ${JWT_SECRET}"));
    }

    @Test
    void production_profile_carries_no_literal_development_secret() throws IOException {
        String production = Files.readString(RESOURCES.resolve("application-prod.yml"));

        // 死值一旦被复制进生产文件，占位符就形同虚设，而且不会有任何报错
        assertFalse(production.contains("sqlpub"), "生产配置不得沿用开发库地址");
        assertFalse(production.contains("campus-bounty-local-jwt"), "生产配置不得沿用开发 JWT 密钥");
    }

    @Test
    void compose_activates_the_production_profile() throws IOException {
        String compose = Files.readString(COMPOSE);

        // DB_URL 这类自定义变量名 Spring 不会自动绑定到 spring.datasource.url，
        // 只有 prod profile 被激活，占位符才会生效；否则后端静默连回开发库，容器里的 mysql 白起
        assertTrue(compose.contains("SPRING_PROFILES_ACTIVE: prod"),
                "compose 未激活 prod profile，生产占位符不会生效");
    }
}

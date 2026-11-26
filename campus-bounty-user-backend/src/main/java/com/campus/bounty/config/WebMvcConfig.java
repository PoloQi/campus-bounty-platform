package com.campus.bounty.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.nio.file.Path;

@Configuration
public class WebMvcConfig implements WebMvcConfigurer {
    private final String uploadDir;

    public WebMvcConfig(@Value("${app.upload-dir:uploads}") String uploadDir) {
        this.uploadDir = uploadDir;
    }

    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        String location = Path.of(uploadDir).toAbsolutePath().normalize().toUri().toString();
        if (!location.endsWith("/")) {
            location += "/";
        }
        // 磁盘上传目录优先；jar 内 demo-evidence/ 作为兜底，演示举证图借此沿用
        // /uploads/ 前缀——双端代理与前端 imageUrl 校验都不必为演示数据开口子
        registry.addResourceHandler("/uploads/**")
                .addResourceLocations(location, "classpath:/demo-evidence/");
    }
}

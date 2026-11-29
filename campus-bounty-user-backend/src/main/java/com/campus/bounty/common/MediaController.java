package com.campus.bounty.common;

import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.regex.Pattern;

/**
 * {@code /uploads/**} 的唯一入口，取代原先的静态资源映射。
 *
 * <p>解析顺序：本机历史文件 → jar 内演示图 → 对象存储重定向 → 404。
 * 保留相对路径语义后，数据库存量数据、前端 {@code /uploads/} 校验、
 * ReviewService / DeliveryService 的路径白名单全部无需改动。
 */
@RestController
public class MediaController {
    /** 只允许单段文件名，挡掉 ../ 与任意子路径；上传侧生成的都是 UUID+.ext。 */
    private static final Pattern SAFE_FILENAME = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,127}");
    private static final String DEMO_DIRECTORY = "demo-evidence/";

    private final FileStorageService storage;

    public MediaController(FileStorageService storage) {
        this.storage = storage;
    }

    @GetMapping("/uploads/{filename}")
    public ResponseEntity<?> serve(@PathVariable String filename) {
        if (!isSafe(filename)) {
            return ResponseEntity.notFound().build();
        }

        Path local = storage.localFile(filename);
        if (Files.isRegularFile(local)) {
            return ResponseEntity.ok()
                    .contentType(MediaTypes.of(filename))
                    .cacheControl(CacheControl.maxAge(Duration.ofDays(30)).cachePublic())
                    .body((Resource) new FileSystemResource(local));
        }

        // 演示举证图随 jar 打包，线上没有对应磁盘文件，必须留这条兜底
        ClassPathResource demo = new ClassPathResource(DEMO_DIRECTORY + filename);
        if (demo.exists()) {
            return ResponseEntity.ok()
                    .contentType(MediaTypes.of(filename))
                    .cacheControl(CacheControl.maxAge(Duration.ofDays(1)).cachePublic())
                    .body((Resource) demo);
        }

        if (storage.isRemote()) {
            // 不缓存重定向：预签名地址有有效期，缓存住会变成死链
            return ResponseEntity.status(HttpStatus.FOUND)
                    .location(storage.remoteLocation(filename))
                    .cacheControl(CacheControl.noStore())
                    .build();
        }

        return ResponseEntity.notFound().build();
    }

    private static boolean isSafe(String filename) {
        return SAFE_FILENAME.matcher(filename).matches() && !filename.contains("..");
    }
}

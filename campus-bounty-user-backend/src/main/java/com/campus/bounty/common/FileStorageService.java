package com.campus.bounty.common;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

@Service
public class FileStorageService {
    private static final long MAX_SIZE = 5L * 1024 * 1024;
    static final String FILE_TOO_LARGE_MESSAGE = "文件大小不能超过 5 MB";
    private static final Set<String> IMAGE_EXTENSIONS = Set.of("jpg", "jpeg", "png", "gif", "webp");
    /**
     * 交付附件允许的常见文档类型。刻意不收 html/svg/xml/js：
     * 这些内容由 /uploads/** 同源返回，直接打开可能执行脚本。
     */
    private static final Set<String> ATTACHMENT_EXTENSIONS = Set.of(
            "jpg", "jpeg", "png", "gif", "webp",
            "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx",
            "txt", "md", "csv", "zip", "rar", "7z");

    private final Path uploadDir;

    public FileStorageService(@Value("${app.upload-dir:uploads}") String uploadDir) {
        this.uploadDir = Path.of(uploadDir).toAbsolutePath().normalize();
    }

    /** 头像、社区图片等只接受图片的入口。 */
    public String store(MultipartFile file) {
        return save(file, IMAGE_EXTENSIONS, "仅支持jpg、jpeg、png、gif、webp图片");
    }

    /** 交付凭证等通用附件入口。 */
    public String storeAttachment(MultipartFile file) {
        return save(file, ATTACHMENT_EXTENSIONS,
                "仅支持图片或常见文档格式（PDF、Office、TXT、MD、CSV、ZIP 等）");
    }

    private String save(MultipartFile file, Set<String> allowedExtensions, String unsupportedMessage) {
        if (file == null || file.isEmpty()) {
            throw new BizException("文件不能为空");
        }
        if (file.getSize() > MAX_SIZE) {
            throw new BizException(FILE_TOO_LARGE_MESSAGE);
        }

        String originalFilename = file.getOriginalFilename();
        int dotIndex = originalFilename == null ? -1 : originalFilename.lastIndexOf('.');
        if (dotIndex < 0 || dotIndex == originalFilename.length() - 1) {
            throw new BizException(unsupportedMessage);
        }
        String extension = originalFilename.substring(dotIndex + 1).toLowerCase(Locale.ROOT);
        if (!allowedExtensions.contains(extension)) {
            throw new BizException(unsupportedMessage);
        }

        String filename = UUID.randomUUID() + "." + extension;
        try {
            Files.createDirectories(uploadDir);
            file.transferTo(uploadDir.resolve(filename));
        } catch (IOException e) {
            throw new BizException(50000, "文件保存失败");
        }
        return "/uploads/" + filename;
    }
}

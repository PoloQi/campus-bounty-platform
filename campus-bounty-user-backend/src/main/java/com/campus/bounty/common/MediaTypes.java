package com.campus.bounty.common;

import org.springframework.http.MediaType;

import java.util.Locale;
import java.util.Map;

/**
 * 扩展名 → Content-Type。刻意不依赖 {@code Files.probeContentType}：
 * 它走操作系统注册表，Windows 与 Linux 结果不一致，容器里常常返回 null。
 * 这里只覆盖上传白名单内的类型，其余一律按二进制流下发。
 */
final class MediaTypes {
    private static final MediaType DOCX = MediaType.parseMediaType(
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document");
    private static final MediaType XLSX = MediaType.parseMediaType(
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
    private static final MediaType PPTX = MediaType.parseMediaType(
            "application/vnd.openxmlformats-officedocument.presentationml.presentation");

    private static final Map<String, MediaType> BY_EXTENSION = Map.ofEntries(
            Map.entry("jpg", MediaType.IMAGE_JPEG),
            Map.entry("jpeg", MediaType.IMAGE_JPEG),
            Map.entry("png", MediaType.IMAGE_PNG),
            Map.entry("gif", MediaType.IMAGE_GIF),
            Map.entry("webp", MediaType.parseMediaType("image/webp")),
            Map.entry("svg", MediaType.parseMediaType("image/svg+xml")),
            Map.entry("pdf", MediaType.APPLICATION_PDF),
            Map.entry("doc", MediaType.parseMediaType("application/msword")),
            Map.entry("docx", DOCX),
            Map.entry("xls", MediaType.parseMediaType("application/vnd.ms-excel")),
            Map.entry("xlsx", XLSX),
            Map.entry("ppt", MediaType.parseMediaType("application/vnd.ms-powerpoint")),
            Map.entry("pptx", PPTX),
            Map.entry("txt", MediaType.parseMediaType("text/plain;charset=UTF-8")),
            Map.entry("md", MediaType.parseMediaType("text/markdown;charset=UTF-8")),
            Map.entry("csv", MediaType.parseMediaType("text/csv;charset=UTF-8")),
            Map.entry("zip", MediaType.parseMediaType("application/zip")),
            Map.entry("rar", MediaType.parseMediaType("application/vnd.rar")),
            Map.entry("7z", MediaType.parseMediaType("application/x-7z-compressed")));

    static MediaType of(String filename) {
        int dot = filename.lastIndexOf('.');
        if (dot < 0 || dot == filename.length() - 1) {
            return MediaType.APPLICATION_OCTET_STREAM;
        }
        String extension = filename.substring(dot + 1).toLowerCase(Locale.ROOT);
        return BY_EXTENSION.getOrDefault(extension, MediaType.APPLICATION_OCTET_STREAM);
    }

    private MediaTypes() {
    }
}

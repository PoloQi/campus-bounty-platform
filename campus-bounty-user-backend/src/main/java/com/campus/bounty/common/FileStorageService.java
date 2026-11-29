package com.campus.bounty.common;

import com.campus.bounty.config.StorageProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import software.amazon.awssdk.services.s3.presigner.model.GetObjectPresignRequest;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/**
 * 上传文件的落盘/入桶与读取定位。
 *
 * <p>对外始终返回 {@code /uploads/<uuid>.<ext>}：数据库里存的、前端校验的都是这个相对路径。
 * 具体文件放在本机磁盘还是对象存储由 {@code app.storage.mode} 决定，
 * 因此切换存储方式不需要改库、不需要改前端。
 */
@Slf4j
@Service
public class FileStorageService {
    private static final long MAX_SIZE = 5L * 1024 * 1024;
    static final String FILE_TOO_LARGE_MESSAGE = "文件大小不能超过 5 MB";
    static final String PATH_PREFIX = "/uploads/";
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
    private final StorageProperties properties;
    private final S3Client s3Client;
    private final S3Presigner s3Presigner;

    public FileStorageService(@Value("${app.upload-dir:uploads}") String uploadDir,
                              StorageProperties properties,
                              ObjectProvider<S3Client> s3ClientProvider,
                              ObjectProvider<S3Presigner> s3PresignerProvider) {
        this.uploadDir = Path.of(uploadDir).toAbsolutePath().normalize();
        this.properties = properties;
        properties.validate();
        this.s3Client = s3ClientProvider.getIfAvailable();
        this.s3Presigner = s3PresignerProvider.getIfAvailable();
        if (properties.isRemote()) {
            if (this.s3Client == null || this.s3Presigner == null) {
                throw new IllegalStateException("app.storage.mode=s3，但 S3 客户端未初始化");
            }
            log.info("文件存储：对象存储 bucket={} endpoint={} keyPrefix={}",
                    properties.getBucket(), properties.getEndpoint(), properties.getKeyPrefix());
        } else {
            // 刻意用 WARN：多人共用远程库时，local 模式不只是"自己的图别人看不到"，
            // 别人传进桶里的图在本机也会 404，整个应用看起来像坏了。启动时必须刺眼。
            log.warn("文件存储：本地目录 {} —— 当前为 local 模式。若数据库是共享的，"
                    + "你上传的图片别人看不到，别人已上传的图片你也会 404；"
                    + "请在仓库根目录放 storage-local.properties（模板见 .example）启用对象存储。",
                    this.uploadDir);
        }
    }

    public boolean isRemote() {
        return properties.isRemote();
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

    /** 本机可能存在的历史文件（含 jar 内演示图之外的旧上传）。 */
    public Path localFile(String filename) {
        return uploadDir.resolve(filename);
    }

    /**
     * 远端对象的读取地址：配置了公网基地址就直接指向它，
     * 否则签发临时地址，兼容「公有读」与「私有读」两种桶。
     */
    public URI remoteLocation(String filename) {
        String base = properties.publicBase();
        String key = properties.objectKey(filename);
        if (!base.isEmpty()) {
            return URI.create(base + "/" + key);
        }
        if (s3Presigner == null) {
            throw new IllegalStateException("S3Presigner 未初始化，无法签发预签名地址");
        }
        GetObjectRequest request = GetObjectRequest.builder()
                .bucket(properties.getBucket())
                .key(key)
                .build();
        return URI.create(s3Presigner.presignGetObject(GetObjectPresignRequest.builder()
                        .signatureDuration(properties.getPresignTtl())
                        .getObjectRequest(request)
                        .build())
                .url()
                .toString());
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
            if (properties.isRemote()) {
                putObject(filename, file);
            } else {
                Files.createDirectories(uploadDir);
                file.transferTo(uploadDir.resolve(filename));
            }
        } catch (IOException | SdkException e) {
            // 具体原因（密钥错误、桶不存在、网络不通）只进日志，不回给前端
            log.error("保存上传文件失败 filename={}", filename, e);
            throw new BizException(50000, "文件保存失败");
        }
        return PATH_PREFIX + filename;
    }

    private void putObject(String filename, MultipartFile file) throws IOException {
        String key = properties.objectKey(filename);
        // 必须按字节提交：以 InputStream 提交时 SDK 会启用 aws-chunked 签名，
        // 部分 S3 兼容服务（COS、七牛）落盘的会是带帧头的分块数据而非原文件。
        // 上限 5 MB，读进内存的代价可以接受。
        byte[] payload = file.getBytes();
        s3Client.putObject(PutObjectRequest.builder()
                        .bucket(properties.getBucket())
                        .key(key)
                        .contentType(MediaTypes.of(filename).toString())
                        .contentLength((long) payload.length)
                        .build(),
                RequestBody.fromBytes(payload));
    }
}

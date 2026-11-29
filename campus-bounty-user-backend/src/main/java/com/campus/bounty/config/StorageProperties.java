package com.campus.bounty.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.util.Locale;

/**
 * 文件存储配置。
 *
 * <p>两种模式：
 * <ul>
 *   <li>{@code local}：文件写本机磁盘 {@code app.upload-dir}，仅当前机器可见——这是历史行为，
 *       多人各自起后端、共用远程数据库时，别人必然看不到图片。</li>
 *   <li>{@code s3}：文件写 S3 兼容对象存储，任意机器都能取到。接口对外仍返回
 *       {@code /uploads/<uuid>.<ext>}，由 {@link com.campus.bounty.common.MediaController}
 *       302 到对象存储，所以数据库存量数据、前端路径校验全部无需改动。</li>
 * </ul>
 */
@Getter
@Setter
@ConfigurationProperties(prefix = "app.storage")
public class StorageProperties {
    /** local | s3 */
    private String mode = "local";
    /** 形如 https://cos.ap-guangzhou.myqcloud.com；MinIO 为 http://host:9000 */
    private String endpoint = "";
    /** 七牛/腾讯云需要真实地域（ap-guangzhou、cn-east-1 等），Cloudflare R2 填 auto */
    private String region = "us-east-1";
    private String bucket = "";
    private String accessKey = "";
    private String secretKey = "";
    /** 桶的公网读地址；填了就直接 302 过去，留空则改用临时预签名地址（适用私有读桶） */
    private String publicBaseUrl = "";
    /** 对象键前缀，默认 uploads/，避免与桶内其他业务混在一起 */
    private String keyPrefix = "uploads/";
    /**
     * 是否使用 path-style 寻址。
     *
     * <p>腾讯云 COS 必须为 false（虚拟主机风格），否则返回 403
     * "must be addressed using COS virtual-styled domain"；
     * 本地 MinIO 通常用 true。默认 true 是为了兼容自建服务，
     * 接 COS 时务必在配置里显式关掉。
     */
    private boolean forcePathStyle = true;
    /** 预签名有效期，仅在未配置 publicBaseUrl 时生效 */
    private Duration presignTtl = Duration.ofHours(1);

    public boolean isRemote() {
        return "s3".equalsIgnoreCase(trim(mode));
    }

    /** 启动即校验，避免把配置错误拖到第一次上传才暴露。 */
    public void validate() {
        String value = trim(mode).toLowerCase(Locale.ROOT);
        if (!value.equals("local") && !value.equals("s3")) {
            throw new IllegalStateException("app.storage.mode 只支持 local 或 s3，当前为：" + mode);
        }
        if (!isRemote()) {
            return;
        }
        requireText(endpoint, "STORAGE_ENDPOINT");
        requireText(bucket, "STORAGE_BUCKET");
        requireText(accessKey, "STORAGE_ACCESS_KEY");
        requireText(secretKey, "STORAGE_SECRET_KEY");
        requireText(region, "STORAGE_REGION");
        if (presignTtl == null || presignTtl.isNegative() || presignTtl.isZero()) {
            throw new IllegalStateException("app.storage.presign-ttl 必须为正的时长，例如 PT1H");
        }
    }

    public String objectKey(String filename) {
        String prefix = trim(keyPrefix);
        while (prefix.startsWith("/")) {
            prefix = prefix.substring(1);
        }
        if (!prefix.isEmpty() && !prefix.endsWith("/")) {
            prefix = prefix + "/";
        }
        return prefix + filename;
    }

    /** 公网基地址，去掉结尾斜杠；未配置返回空串。 */
    public String publicBase() {
        String base = trim(publicBaseUrl);
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        return base;
    }

    private static void requireText(String value, String envName) {
        if (trim(value).isEmpty()) {
            throw new IllegalStateException("对象存储缺少配置：" + envName + "（或 app.storage 对应项）");
        }
    }

    private static String trim(String value) {
        return value == null ? "" : value.trim();
    }
}

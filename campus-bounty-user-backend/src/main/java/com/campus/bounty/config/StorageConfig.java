package com.campus.bounty.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3Configuration;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

import java.net.URI;

/**
 * 仅当 {@code app.storage.mode=s3} 时才创建客户端，
 * 本地模式不会去连对象存储，也不会因为缺少密钥而启动失败。
 */
@Configuration
@EnableConfigurationProperties(StorageProperties.class)
public class StorageConfig {

    @Bean
    @ConditionalOnProperty(name = "app.storage.mode", havingValue = "s3")
    public S3Client s3Client(StorageProperties properties) {
        return S3Client.builder()
                .endpointOverride(endpoint(properties))
                .region(Region.of(properties.getRegion().trim()))
                .credentialsProvider(credentials(properties))
                .serviceConfiguration(serviceConfiguration(properties))
                .build();
    }

    @Bean
    @ConditionalOnProperty(name = "app.storage.mode", havingValue = "s3")
    public S3Presigner s3Presigner(StorageProperties properties) {
        return S3Presigner.builder()
                .endpointOverride(endpoint(properties))
                .region(Region.of(properties.getRegion().trim()))
                .credentialsProvider(credentials(properties))
                .serviceConfiguration(serviceConfiguration(properties))
                .build();
    }

    private static S3Configuration serviceConfiguration(StorageProperties properties) {
        return S3Configuration.builder()
                .pathStyleAccessEnabled(properties.isForcePathStyle())
                // 关闭 aws-chunked：HTTP 端点（本地 MinIO、内网对象存储）下 SDK 默认给
                // 请求体套上分块签名帧，落盘就不是原文件；七牛/COS 走 HTTPS 虽不受影响，
                // 但统一关掉对兼容性更稳妥，5 MB 以内的图片也无需分块上传。
                .chunkedEncodingEnabled(false)
                .build();
    }

    private static URI endpoint(StorageProperties properties) {
        String value = properties.getEndpoint().trim();
        return URI.create(value.endsWith("/") ? value.substring(0, value.length() - 1) : value);
    }

    private static StaticCredentialsProvider credentials(StorageProperties properties) {
        return StaticCredentialsProvider.create(AwsBasicCredentials.create(
                properties.getAccessKey().trim(), properties.getSecretKey().trim()));
    }
}

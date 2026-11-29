package com.campus.bounty.trade.dto;

import java.time.LocalDateTime;

/**
 * 交付凭证校验结果。
 *
 * <p>{@code status} 三态而不是布尔：{@code NO_DIGEST} 表示「这张凭证是 S4 之前生成的，
 * 从来没有摘要」，它既不是一致也不是被改过。把它压成 false 会让运维以为有人篡改历史数据，
 * 而那批数据根本没被保护过。
 *
 * <p>只回前 12 位摘要：完整的 64 位十六进制对核对没有帮助，反而方便被复制去伪造。
 */
public record DeliveryVerifyView(Long orderId, Long deliveryId, String status, boolean matches,
                                 String digestShort, String storedDigestShort, LocalDateTime checkedAt) {
    public static final String CONSISTENT = "CONSISTENT";
    public static final String MISMATCH = "MISMATCH";
    public static final String NO_DIGEST = "NO_DIGEST";
}

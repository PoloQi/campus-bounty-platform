package com.campus.bounty.trade.dto;

import com.campus.bounty.trade.Delivery;
import lombok.Data;

import java.time.LocalDateTime;

/** 交付凭证视图：说明、附件与提交时间。 */
@Data
public class DeliveryView {
    /** 短摘要长度：够区分不同凭证，又不至于让人直接复制去伪造 */
    private static final int SHORT_DIGEST_LENGTH = 12;

    private Long id;
    private Long orderId;
    private String note;
    private String images;
    private String files;
    private String digest;
    /** 摘要前 12 位；历史凭证没有摘要时返回 null，前端显示「无摘要」而不是空白 */
    private String digestShort;
    private LocalDateTime createdAt;

    public static DeliveryView of(Delivery delivery) {
        DeliveryView view = new DeliveryView();
        view.id = delivery.getId();
        view.orderId = delivery.getOrderId();
        view.note = delivery.getNote();
        view.images = delivery.getImages();
        view.files = delivery.getFiles();
        view.digest = delivery.getDigest();
        view.digestShort = shorten(delivery.getDigest());
        view.createdAt = delivery.getCreatedAt();
        return view;
    }

    public static String shorten(String digest) {
        return digest == null || digest.length() < SHORT_DIGEST_LENGTH
                ? null : digest.substring(0, SHORT_DIGEST_LENGTH);
    }
}

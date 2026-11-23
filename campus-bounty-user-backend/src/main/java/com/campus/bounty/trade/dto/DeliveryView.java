package com.campus.bounty.trade.dto;

import com.campus.bounty.trade.Delivery;
import com.campus.bounty.trade.DeliveryMode;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 交付凭证视图。核销码只给卖家看——买家必须由对方当面告知，
 * 否则"当面核销"就退化成"系统自己确认"。
 */
@Data
public class DeliveryView {
    private Long id;
    private Long orderId;
    private DeliveryMode mode;
    private String note;
    private String images;
    private String files;
    private String digest;
    private String verifyCode;
    private LocalDateTime verifyExpireAt;
    private LocalDateTime verifiedAt;
    private int verifyFailCount;
    private LocalDateTime createdAt;

    public static DeliveryView of(Delivery delivery, boolean revealCode) {
        DeliveryView view = new DeliveryView();
        view.id = delivery.getId();
        view.orderId = delivery.getOrderId();
        view.mode = delivery.getMode();
        view.note = delivery.getNote();
        view.images = delivery.getImages();
        view.files = delivery.getFiles();
        view.digest = delivery.getDigest();
        view.verifyExpireAt = delivery.getVerifyExpireAt();
        view.verifiedAt = delivery.getVerifiedAt();
        view.verifyFailCount = delivery.getVerifyFailCount();
        view.createdAt = delivery.getCreatedAt();
        view.verifyCode = revealCode ? delivery.getVerifyCode() : null;
        return view;
    }
}

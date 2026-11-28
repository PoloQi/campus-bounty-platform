package com.campus.bounty.trade.dto;

import com.campus.bounty.trade.Delivery;
import lombok.Data;

import java.time.LocalDateTime;

/** 交付凭证视图：说明、附件与提交时间。 */
@Data
public class DeliveryView {
    private Long id;
    private Long orderId;
    private String note;
    private String images;
    private String files;
    private String digest;
    private LocalDateTime createdAt;

    public static DeliveryView of(Delivery delivery) {
        DeliveryView view = new DeliveryView();
        view.id = delivery.getId();
        view.orderId = delivery.getOrderId();
        view.note = delivery.getNote();
        view.images = delivery.getImages();
        view.files = delivery.getFiles();
        view.digest = delivery.getDigest();
        view.createdAt = delivery.getCreatedAt();
        return view;
    }
}

package com.campus.bounty.trade;

import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * 交付凭证。纠纷时仲裁员能看到的"事实"，就是这张表里的这一行：
 * 谁在什么时候、以什么方式、提交了什么材料。
 */
@Entity
@Table(name = "t_delivery")
@Getter
@Setter
public class Delivery {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "order_id", nullable = false)
    private Long orderId;

    @Column(name = "seller_id", nullable = false)
    private Long sellerId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private DeliveryMode mode = DeliveryMode.ONLINE;

    @Column(nullable = false, length = 500)
    private String note;

    @Column(length = 1000)
    private String images;

    @Column(length = 1000)
    private String files;

    /** 凭证内容摘要，任何字段事后被改都会对不上 */
    @JsonIgnore
    @Column(columnDefinition = "char(64)")
    private String digest;

    /** 线下核销码。只对卖家可见，买家必须由对方当面告知 */
    @JsonIgnore
    @Column(name = "verify_code", columnDefinition = "char(6)")
    private String verifyCode;

    @Column(name = "verify_expire_at")
    private LocalDateTime verifyExpireAt;

    @Column(name = "verified_at")
    private LocalDateTime verifiedAt;

    @Column(name = "verify_fail_count", nullable = false)
    private int verifyFailCount;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt = LocalDateTime.now();

    public boolean isOffline() {
        return mode == DeliveryMode.OFFLINE;
    }

    public boolean isVerified() {
        return verifiedAt != null;
    }
}

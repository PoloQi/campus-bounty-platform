package com.campus.bounty.wallet;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 对账结果落库。
 *
 * <p>对账的价值不在"跑一次得到 0"，而在于**留下每次跑过的证据**：
 * 哪天不平、差多少、几个用户的账对不上。没有这张表，对账就只是一个控制台打印。
 */
@Entity
@Table(name = "t_recon_result", uniqueConstraints =
        @UniqueConstraint(name = "uk_recon_date", columnNames = "biz_date"))
@Getter
@Setter
public class ReconResult {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "biz_date", nullable = false)
    private LocalDate bizDate;

    @Column(name = "frozen_sum", nullable = false, precision = 30, scale = 2)
    private BigDecimal frozenSum;

    @Column(name = "inflight_sum", nullable = false, precision = 30, scale = 2)
    private BigDecimal inflightSum;

    @Column(name = "escrow_sum", nullable = false, precision = 30, scale = 2)
    private BigDecimal escrowSum;

    @Column(nullable = false, precision = 30, scale = 2)
    private BigDecimal diff;

    @Column(name = "user_mismatch_count", nullable = false)
    private Integer userMismatchCount = 0;

    @Column(length = 500)
    private String detail;

    /** BALANCED 平 / DIFF 有差异 / PARTIAL 存在无分录的历史余额 */
    @Column(nullable = false, length = 16)
    private String status;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt = LocalDateTime.now();
}

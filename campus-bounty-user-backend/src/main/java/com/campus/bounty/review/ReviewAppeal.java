package com.campus.bounty.review;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * 评价申诉单。
 *
 * <p>与 {@code t_verdict_appeal}（裁决复核）刻意分成两张表：裁决复核会动钱、要换人、有改判回滚；
 * 评价申诉只决定「这条评价还展不展示、计不计分」。合成一张表的话，
 * 治理台就无法各排各的队列，状态机也会被迫兼容两套完全不同的结论枚举。
 */
@Entity
@Table(name = "t_review_appeal", uniqueConstraints =
        @UniqueConstraint(name = "uk_review_appeal", columnNames = {"review_id", "applicant_id"}))
@Getter
@Setter
public class ReviewAppeal {
    public static final String STATUS_PENDING = "PENDING";
    public static final String STATUS_HANDLED = "HANDLED";

    public static final String RESULT_UPHELD = "UPHELD";
    public static final String RESULT_FOLD_OR_HIDE = "FOLD_OR_HIDE";
    public static final String RESULT_REJECTED = "REJECTED";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "review_id", nullable = false)
    private Long reviewId;

    /** 申诉人只能是评价的接收方，唯一键挡的是「同一个人对同一条重复申诉」 */
    @Column(name = "applicant_id", nullable = false)
    private Long applicantId;

    /** FALSE 虚假 / MALICIOUS 恶意 / IRRELEVANT 无关 / ABUSIVE 不当 */
    @Column(nullable = false, length = 24)
    private String type;

    @Column(nullable = false, length = 500)
    private String reason;

    @Column(length = 1000)
    private String evidence;

    @Column(nullable = false, length = 16)
    private String status = STATUS_PENDING;

    @Column(name = "handler_id")
    private Long handlerId;

    @Column(length = 16)
    private String result;

    @Column(length = 300)
    private String comment;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt = LocalDateTime.now();

    @Column(name = "handled_at")
    private LocalDateTime handledAt;
}

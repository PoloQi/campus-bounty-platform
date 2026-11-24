package com.campus.bounty.dispute;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * 裁决复核申请。
 *
 * <p>唯一键是 (verdict_id, applicant_id)：同一个裁决单，同一方只能申请一次。
 * 但「每方每案一次」这个业务限制不能只靠它——改判会生成新裁决单，
 * 新 verdictId 会让唯一键形同虚设，所以服务层还要按 case_id 再数一次。
 */
@Entity
@Table(name = "t_verdict_appeal", uniqueConstraints = @UniqueConstraint(
        name = "uk_verdict_appeal", columnNames = {"verdict_id", "applicant_id"}))
@Getter
@Setter
public class VerdictAppeal {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "verdict_id", nullable = false)
    private Long verdictId;

    /** 冗余案件 id：按案件做「每方一次」计数的唯一依据 */
    @Column(name = "case_id", nullable = false)
    private Long caseId;

    @Column(name = "applicant_id", nullable = false)
    private Long applicantId;

    /** L3 换人复核 / L4 教师终审 */
    @Column(nullable = false, length = 8)
    private String stage = "L3";

    @Column(nullable = false, length = 500)
    private String reason;

    @Column(length = 1000)
    private String evidence;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private VerdictAppealStatus status = VerdictAppealStatus.PENDING;

    @Column(name = "reviewer_id")
    private Long reviewerId;

    /** 改判后生成的新裁决单，原单会被标为 SUPERSEDED */
    @Column(name = "new_verdict_id")
    private Long newVerdictId;

    @Enumerated(EnumType.STRING)
    @Column(length = 16)
    private VerdictAppealResult result;

    @Column(length = 500)
    private String comment;

    /** 受理截止 = 原裁决执行时间 + 7 天，过期不再受理 */
    @Column(name = "expire_at")
    private LocalDateTime expireAt;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt = LocalDateTime.now();

    @Column(name = "handled_at")
    private LocalDateTime handledAt;
}

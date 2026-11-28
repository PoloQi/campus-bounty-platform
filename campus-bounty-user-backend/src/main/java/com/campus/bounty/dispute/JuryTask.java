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
 * 陪审任务。一人一案一条，投票后不可修改，
 * vote 为 null 表示还没投——这就是"盲投"能实现的原因：票在库里，但谁都能看到自己那条。
 */
@Entity
@Table(name = "t_jury_task", uniqueConstraints = @UniqueConstraint(
        name = "uk_jury_case_juror", columnNames = {"case_id", "juror_id"}))
@Getter
@Setter
public class JuryTask {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "case_id", nullable = false)
    private Long caseId;

    @Column(name = "juror_id", nullable = false)
    private Long jurorId;

    @Enumerated(EnumType.STRING)
    @Column(length = 8)
    private PartyRole vote;

    @Column(columnDefinition = "TEXT")
    private String reason;

    @Column(name = "assigned_at", nullable = false)
    private LocalDateTime assignedAt = LocalDateTime.now();

    @Column(name = "voted_at")
    private LocalDateTime votedAt;

    @Column(name = "expire_at", nullable = false)
    private LocalDateTime expireAt;

    @Column(name = "reward_status", length = 16)
    private String rewardStatus;

    @Column(name = "reward_amount", precision = 10, scale = 2)
    private java.math.BigDecimal rewardAmount;

    @Column(name = "reward_log_id", unique = true)
    private Long rewardLogId;

    public boolean hasVoted() {
        return vote != null;
    }
}

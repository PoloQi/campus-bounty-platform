package com.campus.bounty.dispute;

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
 * 陪审员表现。连续缺席 3 次暂停 30 天——不是为了惩罚，
 * 而是让"随机抽取"真的随机，否则抽到的总是那几个愿意干活的人。
 */
@Entity
@Table(name = "t_juror_stat", uniqueConstraints = @UniqueConstraint(
        name = "uk_juror_user", columnNames = "user_id"))
@Getter
@Setter
public class JurorStat {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Column(name = "voted_count", nullable = false)
    private int votedCount;

    @Column(name = "agree_count", nullable = false)
    private int agreeCount;

    @Column(name = "missed_count", nullable = false)
    private int missedCount;

    @Column(name = "consecutive_missed", nullable = false)
    private int consecutiveMissed;

    @Column(name = "suspended_until")
    private LocalDateTime suspendedUntil;
}

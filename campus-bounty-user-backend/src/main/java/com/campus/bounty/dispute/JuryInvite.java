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
 * 评审邀请。与 {@link JuryTask} 是两件事：
 *
 * <p>任务是「他真的投了票」，会写评审事实、参与一致率统计；
 * 邀请只是「我们问过他要不要来」，被忽略、被拒绝都不产生任何信用后果。
 * 把两者合并成一张表，会让「收到邀请但没投」被误算成缺席。
 */
@Entity
@Table(name = "t_jury_invite", uniqueConstraints = @UniqueConstraint(
        name = "uk_jury_invite_case_juror", columnNames = {"case_id", "juror_id"}))
@Getter
@Setter
public class JuryInvite {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "case_id", nullable = false)
    private Long caseId;

    @Column(name = "juror_id", nullable = false)
    private Long jurorId;

    /** 第几轮发出：1 首轮（T0+24h）、2 次轮（T0+36h） */
    @Column(name = "round_no", nullable = false, columnDefinition = "tinyint")
    private int roundNo;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private JuryInviteStatus status = JuryInviteStatus.PENDING;

    @Column(name = "invited_at", nullable = false)
    private LocalDateTime invitedAt = LocalDateTime.now();

    @Column(name = "expire_at", nullable = false)
    private LocalDateTime expireAt;
}

package com.campus.bounty.trade;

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
 * 邀请屏蔽：被邀请人拒绝时可勾选「不再接收此人邀请」。
 *
 * <p>做成独立表而不是往 {@code t_user} 上加一列，是因为它是一种<b>关系</b>：
 * 一个人可以屏蔽多个发布者，位图列存不下，JSON 列又查不动。
 */
@Entity
@Table(name = "t_invite_block", uniqueConstraints =
        @UniqueConstraint(name = "uk_invite_block", columnNames = {"invitee_id", "publisher_id"}))
@Getter
@Setter
public class InviteBlock {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "invitee_id", nullable = false)
    private Long inviteeId;

    @Column(name = "publisher_id", nullable = false)
    private Long publisherId;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt = LocalDateTime.now();
}

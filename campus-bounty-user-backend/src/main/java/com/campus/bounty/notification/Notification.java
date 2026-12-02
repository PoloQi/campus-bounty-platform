package com.campus.bounty.notification;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

@Entity
@Table(name = "t_notification")
@Getter
@Setter
public class Notification {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Column(nullable = false, length = 24)
    private String type;

    @Column(nullable = false, length = 300)
    private String content;

    @Column(name = "ref_id")
    private Long refId;

    /**
     * 触发者，仅社区互动类通知使用。
     *
     * <p>存在的理由是去重：「同一个人今天已经提醒过」必须能区分是谁，
     * 否则一条帖子当天只有第一个点赞的人能触发通知，后续点赞全被吞掉。
     * 交易类通知不需要它，所以可空。
     */
    @Column(name = "actor_id")
    private Long actorId;

    @Column(name = "is_read", nullable = false)
    private boolean read = false;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt = LocalDateTime.now();
}

package com.campus.bounty.community;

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
 * 帖子收藏。
 *
 * <p>与 {@link PostLike} 同构：唯一约束保证同一用户对同一帖子只有一条记录，
 * 因此「重复收藏」与「重复点赞」一样是幂等的切换，不需要额外判重。
 *
 * <p>为什么单独建表而不是复用 post_like 加 type 列：两者的语义与排序权重不同
 * （收藏计入热度 4 分，点赞 1 分），拆开后各自的索引与统计 SQL 都更直接。
 */
@Entity
@Table(name = "t_post_favorite", uniqueConstraints =
        @UniqueConstraint(name = "uk_post_favorite_user", columnNames = {"post_id", "user_id"}))
@Getter
@Setter
public class PostFavorite {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "post_id", nullable = false)
    private Long postId;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt = LocalDateTime.now();
}

package com.campus.bounty.community;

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
@Table(name = "t_post")
@Getter
@Setter
public class Post {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "author_id", nullable = false)
    private Long authorId;

    @Column(nullable = false, length = 2000)
    private String content;

    @Column(length = 1000)
    private String images;

    @Column(length = 200)
    private String tags;

    @Column(name = "like_count", nullable = false)
    private Integer likeCount = 0;

    @Column(name = "favorite_count", nullable = false)
    private Integer favoriteCount = 0;

    /**
     * 热度分，写入时由 {@link PostStatsService} 维护。
     *
     * <p>存成列是因为排序要能走索引：读时现算就得全表扫，而它的输入
     * （赞/评论/收藏/发帖时间）只在互动发生时才变，没有定时重算的必要。
     */
    @Column(name = "hot_score", nullable = false)
    private Double hotScore = 0.0;

    @Column(nullable = false, length = 16)
    private String status = "VISIBLE";

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt = LocalDateTime.now();
}

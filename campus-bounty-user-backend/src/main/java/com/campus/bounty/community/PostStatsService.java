package com.campus.bounty.community;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.ZoneOffset;

/**
 * 帖子热度与计数的维护。
 *
 * <p>抽成独立 bean 而不是塞进 PostService，是为了打破循环：
 * {@link CommentService} 和 {@link FavoriteService} 都要在互动后刷新热度，
 * 如果刷新逻辑留在 PostService，它们就得反向依赖 PostService，
 * 而 PostService 已经依赖 CommentRepository。
 */
@Service
@RequiredArgsConstructor
public class PostStatsService {
    /**
     * 时间项分母。沿用 Reddit 的 45000：约 12.5 小时的时间差 ≈ 一个数量级的票数差，
     * 即「半天前的高票帖，需要十倍互动才能压过刚发的帖」。
     */
    static final double TIME_DIVISOR = 45000d;

    /**
     * Reddit 原公式的时间基准。减掉它只是为了让分数落在 1.4 万这个量级，
     * 便于人肉看日志；对排序没有影响。
     */
    static final double EPOCH_OFFSET = 1134028003d;

    /** 权重关系取自小红书 CES：评论比点赞"贵"，收藏代表"以后要用"，最贵。 */
    private static final int LIKE_WEIGHT = 1;
    private static final int COMMENT_WEIGHT = 3;
    private static final int FAVORITE_WEIGHT = 4;

    private final CommentRepository commentRepository;

    /**
     * 计算热度分。
     *
     * <p>没有任何互动的新帖不是 0 分，而是 {@code log10(1)=0} 加上时间项——
     * 这正是 hot 与 latest 的区别：新帖凭时间就能进前排，旧帖要靠互动爬回来。
     *
     * <p><b>刻意偏离 Reddit 原式</b>：原式是 {@code log10(max(votes,1))}，于是
     * <b>1 个赞等于 0 分</b>——对动辄上万赞的 Reddit 无所谓，但校园社区一条帖子只有三五个赞，
     * 那样一来「热门」排序对互动完全没有反应，看起来和「最新」一模一样。
     * 改成 {@code log10(1+votes)} 后，首个赞值 0.30 分（≈3.7 小时），10 个赞值 1.04 分（≈13 小时），
     * 与这个体量的互动量匹配。
     */
    public static double score(int likeCount, long commentCount, int favoriteCount, LocalDateTime createdAt) {
        double votes = LIKE_WEIGHT * (double) likeCount
                + COMMENT_WEIGHT * (double) commentCount
                + FAVORITE_WEIGHT * (double) favoriteCount;
        double order = Math.log10(1 + votes);
        long seconds = (createdAt == null ? LocalDateTime.now() : createdAt).toEpochSecond(ZoneOffset.ofHours(8));
        return order + (seconds - EPOCH_OFFSET) / TIME_DIVISOR;
    }

    /**
     * 按当前明细重算并写回 {@code post.hotScore}。
     *
     * <p>调用方必须在事务内、且持有受管的 Post 实体，否则改了不会落库。
     */
    public void refresh(Post post) {
        long comments = commentRepository.countByPostId(post.getId());
        post.setHotScore(score(post.getLikeCount(), comments, post.getFavoriteCount(), post.getCreatedAt()));
    }
}

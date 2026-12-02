package com.campus.bounty.community;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface PostFavoriteRepository extends JpaRepository<PostFavorite, Long> {
    Optional<PostFavorite> findByPostIdAndUserId(Long postId, Long userId);

    long countByPostId(Long postId);

    /** 一次取回当前用户对这批帖子的收藏记录，避免逐条查询（feed 的 N+1 就是这么来的） */
    List<PostFavorite> findByUserIdAndPostIdIn(Long userId, Collection<Long> postIds);

    /**
     * 我的收藏：按收藏时间倒序。
     *
     * <p>游标是 {@code t_post_favorite.id} 而不是帖子 id——用户今天收藏了一条三个月前的帖子，
     * 它应该排在最前面。因此这里必须把收藏 id 一起查出来，不能只返回 Post。
     */
    @Query("""
            select new com.campus.bounty.community.FavoriteRow(f.id, p)
            from PostFavorite f, Post p
            where f.postId = p.id
              and f.userId = :userId
              and p.status = 'VISIBLE'
              and f.id < :afterId
            order by f.id desc
            """)
    List<FavoriteRow> pageByUser(@Param("userId") Long userId,
                                 @Param("afterId") long afterId,
                                 org.springframework.data.domain.Pageable pageable);
}

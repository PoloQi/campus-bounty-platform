package com.campus.bounty.community;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface PostLikeRepository extends JpaRepository<PostLike, Long> {
    Optional<PostLike> findByPostIdAndUserId(Long postId, Long userId);

    long countByPostId(Long postId);

    /** 与收藏同理：feed 里逐条判断「我赞过没有」会变成 N 次查询 */
    List<PostLike> findByUserIdAndPostIdIn(Long userId, Collection<Long> postIds);
}

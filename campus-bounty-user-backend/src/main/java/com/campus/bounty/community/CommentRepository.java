package com.campus.bounty.community;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;

public interface CommentRepository extends JpaRepository<Comment, Long> {
    List<Comment> findByPostIdOrderByIdAsc(Long postId);

    long countByPostId(Long postId);

    /**
     * 一批帖子的评论数，一次说完。
     *
     * <p>原先是每条帖子问一次数据库：14 条帖子就是 15 次往返，
     * 而且这些往返发生在同一个 HTTP 请求里，串起来就是首屏变慢的直接原因。
     *
     * @return 每行为 {@code [postId, count]}
     */
    @Query("select c.postId, count(c) from Comment c where c.postId in :postIds group by c.postId")
    List<Object[]> countByPostIds(@Param("postIds") Collection<Long> postIds);
}

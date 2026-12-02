package com.campus.bounty.community;

import com.campus.bounty.common.BizException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;

/**
 * 帖子收藏。
 *
 * <p>刻意<b>不</b>给作者发通知：收藏是「我以后要用」的私人动作，
 * 告诉作者「有人收藏了你」只会制造焦虑，也拉不开他和点赞的区别。
 * 收藏的价值体现在热度分（权重 4）和「我的收藏」列表上。
 */
@Service
@RequiredArgsConstructor
public class FavoriteService {
    private final PostRepository postRepository;
    private final PostFavoriteRepository favoriteRepository;
    private final PostStatsService postStats;

    @Transactional
    public int toggle(Long postId, Long userId) {
        Post post = postRepository.findByIdForUpdate(postId)
                .filter(item -> "VISIBLE".equals(item.getStatus()))
                .orElseThrow(() -> new BizException("帖子不存在"));
        Optional<PostFavorite> existing = favoriteRepository.findByPostIdAndUserId(postId, userId);
        if (existing.isPresent()) {
            favoriteRepository.delete(existing.get());
            post.setFavoriteCount(Math.max(0, post.getFavoriteCount() - 1));
        } else {
            PostFavorite favorite = new PostFavorite();
            favorite.setPostId(postId);
            favorite.setUserId(userId);
            favoriteRepository.save(favorite);
            post.setFavoriteCount(post.getFavoriteCount() + 1);
        }
        postStats.refresh(post);
        postRepository.save(post);
        return post.getFavoriteCount();
    }
}

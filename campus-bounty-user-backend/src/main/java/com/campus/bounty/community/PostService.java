package com.campus.bounty.community;

import com.campus.bounty.common.BizException;
import com.campus.bounty.common.LikePattern;
import com.campus.bounty.community.dto.CreatePostReq;
import com.campus.bounty.community.dto.PostPage;
import com.campus.bounty.community.dto.PostResp;
import com.campus.bounty.community.dto.UpdatePostReq;
import com.campus.bounty.user.User;
import com.campus.bounty.user.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class PostService {
    private static final int DEFAULT_PAGE_SIZE = 20;
    private static final int MAX_PAGE_SIZE = 50;
    /** 兼容接口 {@code GET /posts} 的返回上限：契约仍是数组，但不再无界返回 */
    private static final int COMPAT_LIMIT = 50;

    private final PostRepository postRepository;
    private final CommentRepository commentRepository;
    private final PostLikeRepository likeRepository;
    private final PostFavoriteRepository favoriteRepository;
    private final UserRepository userRepository;
    private final PostStatsService postStats;

    @Transactional
    public Post create(Long authorId, CreatePostReq request) {
        Post post = new Post();
        post.setAuthorId(authorId);
        post.setContent(request.getContent());
        post.setImages(request.getImages());
        post.setTags(normalizeTags(request.getTags()));
        // 新帖没有互动，时间项可以直接算，省掉一次「回查评论数」的往返
        post.setHotScore(PostStatsService.score(0, 0, 0, post.getCreatedAt()));
        return postRepository.save(post);
    }

    /** 兼容旧调用（单测与首页）：不带「我赞过没有」的视角，默认 false */
    public List<PostResp> feed(String tag) {
        return feed(tag, null);
    }

    public List<PostResp> feed(String tag, Long viewerId) {
        return page(FeedSort.LATEST, tag, null, COMPAT_LIMIT, viewerId).getItems();
    }

    /**
     * 一页信息流。
     *
     * @param cursor 上一页返回的 {@code nextCursor}，原样回传；非法值按首页处理而不是报错，
     *               否则用户刷新到一半的历史游标会让整页 400
     */
    public PostPage page(FeedSort sort, String tag, String cursor, Integer size, Long viewerId) {
        int limit = size == null ? DEFAULT_PAGE_SIZE : Math.max(1, Math.min(size, MAX_PAGE_SIZE));
        List<Post> rows = fetch(sort, LikePattern.token(tag), cursor, limit + 1);
        boolean hasMore = rows.size() > limit;
        List<Post> pageRows = hasMore ? rows.subList(0, limit) : rows;
        String next = hasMore && !pageRows.isEmpty()
                ? nextCursor(sort, pageRows.get(pageRows.size() - 1))
                : null;
        return new PostPage(toResponses(pageRows, viewerId), next, hasMore);
    }

    /** 我的收藏：按收藏时间倒序，被治理删除的帖子自动移出 */
    public PostPage favorites(Long viewerId, String cursor, Integer size) {
        int limit = size == null ? DEFAULT_PAGE_SIZE : Math.max(1, Math.min(size, MAX_PAGE_SIZE));
        List<FavoriteRow> rows = favoriteRepository.pageByUser(viewerId, parseId(cursor),
                PageRequest.of(0, limit + 1));
        boolean hasMore = rows.size() > limit;
        List<FavoriteRow> pageRows = hasMore ? rows.subList(0, limit) : rows;
        String next = hasMore && !pageRows.isEmpty()
                ? String.valueOf(pageRows.get(pageRows.size() - 1).favoriteId())
                : null;
        return new PostPage(toResponses(pageRows.stream().map(FavoriteRow::post).toList(), viewerId),
                next, hasMore);
    }

    public PostResp detail(Long postId, Long viewerId) {
        Post post = postRepository.findById(postId)
                .filter(item -> "VISIBLE".equals(item.getStatus()))
                .orElseThrow(() -> new BizException("帖子不存在"));
        return toResponses(List.of(post), viewerId).get(0);
    }

    public List<PostResp> mine(Long authorId) {
        return toResponses(postRepository.findByAuthorIdOrderByIdDesc(authorId), authorId);
    }

    @Transactional
    public PostResp update(Long postId, Long authorId, UpdatePostReq request) {
        Post post = visibleOwnedPost(postId, authorId);
        post.setContent(request.getContent());
        post.setImages(request.getImages());
        post.setTags(normalizeTags(request.getTags()));
        // 热度只由互动决定，改正文与标签不影响分数
        return toResponses(List.of(postRepository.save(post)), authorId).get(0);
    }

    @Transactional
    public void delete(Long postId, Long authorId) {
        Post post = visibleOwnedPost(postId, authorId);
        post.setStatus("DELETED");
        postRepository.save(post);
    }

    /**
     * 标签归一化：统一成半角逗号分隔、去空白、去重、保持顺序。
     *
     * <p>不归一化的话「运动， 组队」（全角逗号 + 空格）与「运动,组队」在库里是两个不同的值，
     * 精确匹配就会漏。前端虽然也会切一次，但接口不能依赖调用方守规矩。
     */
    static String normalizeTags(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        Set<String> tags = new LinkedHashSet<>();
        for (String token : raw.split("[,，\\n]")) {
            String value = token.trim();
            if (!value.isEmpty()) {
                tags.add(value);
            }
        }
        return tags.isEmpty() ? null : String.join(",", tags);
    }

    private List<Post> fetch(FeedSort sort, String tagPattern, String cursor, int take) {
        Pageable pageable = PageRequest.of(0, take);
        if (sort == FeedSort.HOT) {
            String[] parts = cursor == null ? new String[0] : cursor.split(":", 2);
            double score = Double.MAX_VALUE;
            long id = Long.MAX_VALUE;
            if (parts.length == 2) {
                try {
                    score = Double.parseDouble(parts[0]);
                    id = Long.parseLong(parts[1]);
                } catch (NumberFormatException ignored) {
                    // 游标坏了就回首页，不把 400 抛给用户
                    score = Double.MAX_VALUE;
                    id = Long.MAX_VALUE;
                }
            }
            return postRepository.pageHot(tagPattern, score, id, pageable);
        }
        return postRepository.pageLatest(tagPattern, parseId(cursor), pageable);
    }

    private static String nextCursor(FeedSort sort, Post last) {
        return sort == FeedSort.HOT
                ? last.getHotScore() + ":" + last.getId()
                : String.valueOf(last.getId());
    }

    private static long parseId(String cursor) {
        if (cursor == null || cursor.isBlank()) {
            return Long.MAX_VALUE;
        }
        try {
            long value = Long.parseLong(cursor.trim());
            return value <= 0 ? Long.MAX_VALUE : value;
        } catch (NumberFormatException ignored) {
            return Long.MAX_VALUE;
        }
    }

    private Post visibleOwnedPost(Long postId, Long authorId) {
        Post post = postRepository.findByIdForUpdate(postId)
                .orElseThrow(() -> new BizException("帖子不存在"));
        if (!post.getAuthorId().equals(authorId)) {
            throw new BizException("只有作者可以操作该帖子");
        }
        if (!"VISIBLE".equals(post.getStatus())) {
            throw new BizException("帖子已删除");
        }
        return post;
    }

    private List<PostResp> toResponses(List<Post> posts, Long viewerId) {
        if (posts.isEmpty()) {
            return List.of();
        }
        List<Long> ids = posts.stream().map(Post::getId).toList();
        Map<Long, User> authors = userRepository.findAllById(posts.stream()
                        .map(Post::getAuthorId).distinct().toList()).stream()
                .collect(Collectors.toMap(User::getId, Function.identity()));
        Map<Long, Long> commentCounts = commentCounts(ids);
        Set<Long> liked = likedIds(viewerId, ids);
        Set<Long> favorited = favoritedIds(viewerId, ids);
        return posts.stream().map(post -> {
            User author = authors.get(post.getAuthorId());
            PostResp response = new PostResp();
            response.setId(post.getId());
            response.setAuthorId(post.getAuthorId());
            response.setAuthorNickname(author == null ? "" : author.getNickname());
            response.setAuthorAvatar(author == null ? "" : author.getAvatar());
            response.setContent(post.getContent());
            response.setImages(post.getImages());
            response.setTags(post.getTags());
            response.setLikeCount(post.getLikeCount());
            response.setFavoriteCount(post.getFavoriteCount());
            response.setCommentCount(commentCounts.getOrDefault(post.getId(), 0L));
            response.setLiked(liked.contains(post.getId()));
            response.setFavorited(favorited.contains(post.getId()));
            response.setStatus(post.getStatus());
            response.setCreatedAt(post.getCreatedAt());
            return response;
        }).toList();
    }

    /** 一条分组统计代替 N 次 count */
    private Map<Long, Long> commentCounts(List<Long> ids) {
        Map<Long, Long> counts = new HashMap<>();
        for (Object[] row : commentRepository.countByPostIds(ids)) {
            counts.put((Long) row[0], ((Number) row[1]).longValue());
        }
        return counts;
    }

    private Set<Long> likedIds(Long viewerId, List<Long> ids) {
        if (viewerId == null) {
            return Set.of();
        }
        return likeRepository.findByUserIdAndPostIdIn(viewerId, ids).stream()
                .map(PostLike::getPostId)
                .collect(Collectors.toSet());
    }

    private Set<Long> favoritedIds(Long viewerId, List<Long> ids) {
        if (viewerId == null) {
            return Set.of();
        }
        return favoriteRepository.findByUserIdAndPostIdIn(viewerId, ids).stream()
                .map(PostFavorite::getPostId)
                .collect(Collectors.toSet());
    }
}

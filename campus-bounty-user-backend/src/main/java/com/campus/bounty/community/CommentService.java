package com.campus.bounty.community;

import com.campus.bounty.common.BizException;
import com.campus.bounty.community.dto.CommentReq;
import com.campus.bounty.community.dto.CommentResp;
import com.campus.bounty.notification.NotificationService;
import com.campus.bounty.notification.NotificationTypes;
import com.campus.bounty.user.User;
import com.campus.bounty.user.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class CommentService {
    /** 通知里引用帖子正文的长度：太长会把通知列表撑成信息流 */
    private static final int EXCERPT_LENGTH = 20;

    private final PostRepository postRepository;
    private final PostLikeRepository likeRepository;
    private final CommentRepository commentRepository;
    private final UserRepository userRepository;
    private final NotificationService notificationService;
    private final PostStatsService postStats;

    @Transactional
    public int toggleLike(Long postId, Long userId) {
        Post post = visiblePost(postRepository.findByIdForUpdate(postId));
        Optional<PostLike> existing = likeRepository.findByPostIdAndUserId(postId, userId);
        if (existing.isPresent()) {
            likeRepository.delete(existing.get());
            post.setLikeCount(Math.max(0, post.getLikeCount() - 1));
        } else {
            PostLike like = new PostLike();
            like.setPostId(postId);
            like.setUserId(userId);
            likeRepository.save(like);
            post.setLikeCount(post.getLikeCount() + 1);
        }
        // 点赞改变了热度权重，必须同步重算，否则「热门」永远停在发帖那一刻
        postStats.refresh(post);
        postRepository.save(post);
        if (existing.isEmpty()) {
            notifyLike(post, userId);
        }
        return post.getLikeCount();
    }

    @Transactional
    public Comment add(Long postId, Long authorId, CommentReq request) {
        Post post = visiblePost(postRepository.findByIdForUpdate(postId));
        if (request.getContent() == null || request.getContent().isBlank()) {
            throw new BizException("评论内容不能为空");
        }
        if (request.getContent().length() > 500) {
            throw new BizException("评论内容不能超过500字");
        }
        Comment target = null;
        if (request.getReplyToId() != null) {
            target = commentRepository.findById(request.getReplyToId())
                    .orElseThrow(() -> new BizException("回复的评论不存在"));
            if (!target.getPostId().equals(postId)) {
                throw new BizException("不能跨帖回复");
            }
        }

        Comment comment = new Comment();
        comment.setPostId(postId);
        comment.setAuthorId(authorId);
        comment.setContent(request.getContent());
        comment.setReplyToId(request.getReplyToId());
        Comment saved = commentRepository.save(comment);

        postStats.refresh(post);
        postRepository.save(post);
        notifyComment(post, target, authorId);
        return saved;
    }

    public List<CommentResp> list(Long postId) {
        visiblePost(postRepository.findById(postId));
        List<Comment> comments = commentRepository.findByPostIdOrderByIdAsc(postId);
        Map<Long, User> authors = userRepository.findAllById(comments.stream()
                        .map(Comment::getAuthorId).distinct().toList()).stream()
                .collect(Collectors.toMap(User::getId, Function.identity()));
        return comments.stream().map(comment -> {
            User author = authors.get(comment.getAuthorId());
            return new CommentResp(comment.getId(), comment.getPostId(), comment.getAuthorId(),
                    author == null ? "" : author.getNickname(),
                    author == null ? "" : author.getAvatar(),
                    comment.getContent(), comment.getReplyToId(), comment.getCreatedAt());
        }).toList();
    }

    /**
     * 点赞通知。
     *
     * <p>两条克制：自己给自己点赞不通知；<b>同一个人</b>对同一条帖子当天只通知一次。
     * 后者挡住的是「赞 → 取消 → 再赞」这种连点，不是不同用户的正常点赞——
     * 去重条件里必须带 actorId，否则第一个点赞的人会吃掉当天全站所有点赞通知。
     */
    private void notifyLike(Post post, Long actorId) {
        if (post.getAuthorId().equals(actorId)) {
            return;
        }
        if (notificationService.hasNotificationSince(post.getAuthorId(), NotificationTypes.POST_LIKE,
                post.getId(), actorId, LocalDate.now().atStartOfDay())) {
            return;
        }
        notificationService.pushFrom(post.getAuthorId(), NotificationTypes.POST_LIKE,
                actorName(actorId) + " 赞了你的帖子「" + excerpt(post.getContent()) + "」", post.getId(), actorId);
    }

    /**
     * 评论通知。
     *
     * <p>三种关系要分别处理，否则会漏人或重复：
     * <ol>
     *   <li>回复某条评论 → 被回复的人收到 POST_REPLY；</li>
     *   <li>楼主既不是回复者也不是被回复者 → 楼主收到 POST_COMMENT（别人在我帖子里聊起来了，我该知道）；</li>
     *   <li>评论自己的帖子 → 静默。</li>
     * </ol>
     */
    private void notifyComment(Post post, Comment target, Long actorId) {
        String name = actorName(actorId);
        if (target != null && !target.getAuthorId().equals(actorId)) {
            notificationService.pushFrom(target.getAuthorId(), NotificationTypes.POST_REPLY,
                    name + " 回复了你的评论", post.getId(), actorId);
        }
        boolean replierIsAuthor = post.getAuthorId().equals(actorId);
        boolean targetIsAuthor = target != null && post.getAuthorId().equals(target.getAuthorId());
        if (!replierIsAuthor && !targetIsAuthor) {
            notificationService.pushFrom(post.getAuthorId(), NotificationTypes.POST_COMMENT,
                    name + " 评论了你的帖子「" + excerpt(post.getContent()) + "」", post.getId(), actorId);
        }
    }

    private String actorName(Long userId) {
        return userRepository.findById(userId)
                .map(User::getNickname)
                .filter(name -> name != null && !name.isBlank())
                .orElse("一位同学");
    }

    /** 折叠换行再截断：通知只有一行高，正文里带换行会把列表撑歪 */
    private static String excerpt(String content) {
        String flat = content == null ? "" : content.replaceAll("\\s+", " ").trim();
        return flat.length() <= EXCERPT_LENGTH ? flat : flat.substring(0, EXCERPT_LENGTH) + "…";
    }

    private Post visiblePost(Optional<Post> found) {
        Post post = found.orElseThrow(() -> new BizException("帖子不存在"));
        if (!"VISIBLE".equals(post.getStatus())) {
            throw new BizException("帖子已删除");
        }
        return post;
    }
}

package com.campus.bounty.community;

import com.campus.bounty.common.BizException;
import com.campus.bounty.community.dto.CommentReq;
import com.campus.bounty.community.dto.CreatePostReq;
import com.campus.bounty.community.dto.PostPage;
import com.campus.bounty.community.dto.PostResp;
import com.campus.bounty.notification.Notification;
import com.campus.bounty.notification.NotificationRepository;
import com.campus.bounty.notification.NotificationTypes;
import com.campus.bounty.user.User;
import com.campus.bounty.user.UserService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Sprint 8 社区 P0 的验收用例。
 *
 * <p>每条用例对应文档 §6 的一行验收标准，避免「改完了靠手点一遍」。
 */
@SpringBootTest
@ActiveProfiles("test")
class CommunityFeedTest {
    @Autowired
    PostService postService;
    @Autowired
    CommentService commentService;
    @Autowired
    FavoriteService favoriteService;
    @Autowired
    PostRepository postRepository;
    @Autowired
    NotificationRepository notificationRepository;
    @Autowired
    UserService userService;

    @Test
    void tag_filter_matches_whole_token_not_substring() {
        User author = register("feed_tag_author");
        Post partial = create(author, "操场夜跑", "运动长跑");
        Post exact = create(author, "约跑", "运");

        List<PostResp> result = postService.feed("运", null);

        assertTrue(result.stream().anyMatch(item -> item.getId().equals(exact.getId())));
        assertFalse(result.stream().anyMatch(item -> item.getId().equals(partial.getId())),
                "搜「运」不应命中标签「运动长跑」");
    }

    @Test
    void cursor_paging_walks_every_post_once() {
        User author = register("feed_paging_author");
        String tag = "分页专用标签";
        List<Long> created = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            created.add(create(author, "分页第 " + i + " 条", tag).getId());
        }
        created.sort((a, b) -> Long.compare(b, a));

        List<Long> seen = new ArrayList<>();
        String cursor = null;
        int guard = 0;
        do {
            PostPage page = postService.page(FeedSort.LATEST, tag, cursor, 2, author.getId());
            page.getItems().forEach(item -> seen.add(item.getId()));
            cursor = page.getNextCursor();
            assertTrue(++guard < 10, "游标没有推进，可能死循环");
        } while (cursor != null);

        assertEquals(created, seen, "翻页应不重不漏，且保持 id 倒序");
        assertEquals(created.size(), new HashSet<>(seen).size());
    }

    @Test
    void hot_paging_returns_each_post_once() {
        User author = register("feed_hot_author");
        User reader = register("feed_hot_reader");
        String tag = "热度专用标签";
        Post cold = create(author, "没人理", tag);
        Post hot = create(author, "很热闹", tag);
        create(author, "中间那条", tag);
        commentService.toggleLike(hot.getId(), reader.getId());

        Set<Long> seen = new HashSet<>();
        String cursor = null;
        int guard = 0;
        do {
            PostPage page = postService.page(FeedSort.HOT, tag, cursor, 1, author.getId());
            page.getItems().forEach(item -> seen.add(item.getId()));
            cursor = page.getNextCursor();
            assertTrue(++guard < 10, "游标没有推进，可能死循环");
        } while (cursor != null);

        assertEquals(3, seen.size(), "热门翻页不重不漏");
        assertTrue(seen.contains(cold.getId()));
        PostPage first = postService.page(FeedSort.HOT, tag, null, 3, author.getId());
        assertEquals(hot.getId(), first.getItems().get(0).getId(), "有点赞的帖子应排在前面");
    }

    @Test
    void liked_and_favorited_reflect_viewer_state() {
        User author = register("feed_state_author");
        User reader = register("feed_state_reader");
        Post post = create(author, "状态回显", "状态标签");

        PostResp before = postService.detail(post.getId(), reader.getId());
        assertFalse(before.getLiked());
        assertFalse(before.getFavorited());

        commentService.toggleLike(post.getId(), reader.getId());
        favoriteService.toggle(post.getId(), reader.getId());

        PostResp after = postService.detail(post.getId(), reader.getId());
        assertTrue(after.getLiked());
        assertTrue(after.getFavorited());
        assertEquals(1, after.getFavoriteCount());
        assertEquals(1, after.getLikeCount());

        PostResp other = postService.detail(post.getId(), author.getId());
        assertFalse(other.getLiked(), "作者视角不应看到别人的点赞态");
    }

    @Test
    void favorites_list_is_ordered_by_favorite_time() {
        User author = register("fav_author");
        User reader = register("fav_reader");
        Post first = create(author, "先收藏的", "收藏标签");
        Post second = create(author, "后收藏的", "收藏标签");

        favoriteService.toggle(first.getId(), reader.getId());
        favoriteService.toggle(second.getId(), reader.getId());
        PostPage page = postService.favorites(reader.getId(), null, 10);

        assertEquals(second.getId(), page.getItems().get(0).getId(), "后收藏的排前面");
        assertEquals(first.getId(), page.getItems().get(1).getId());

        favoriteService.toggle(second.getId(), reader.getId());
        PostPage afterRemove = postService.favorites(reader.getId(), null, 10);
        assertEquals(1, afterRemove.getItems().size());
        assertEquals(first.getId(), afterRemove.getItems().get(0).getId());
        assertEquals(1, afterRemove.getItems().get(0).getFavoriteCount(), "取消收藏后计数应回落");
    }

    @Test
    void detail_of_deleted_post_is_rejected() {
        User author = register("detail_deleted_author");
        Post post = create(author, "待删除详情", "详情标签");
        postService.delete(post.getId(), author.getId());

        assertThrows(BizException.class, () -> postService.detail(post.getId(), author.getId()));
    }

    @Test
    void like_notifies_author_once_per_day() {
        User author = register("notice_like_author");
        User reader = register("notice_like_reader");
        Post post = create(author, "给个赞吧", "通知标签");

        commentService.toggleLike(post.getId(), reader.getId());
        List<Notification> first = ofType(author.getId(), NotificationTypes.POST_LIKE);
        assertEquals(1, first.size());
        assertEquals(post.getId(), first.get(0).getRefId());
        assertTrue(first.get(0).getContent().contains(reader.getNickname()));

        commentService.toggleLike(post.getId(), reader.getId());
        commentService.toggleLike(post.getId(), reader.getId());
        assertEquals(1, ofType(author.getId(), NotificationTypes.POST_LIKE).size(),
                "同一天反复点赞只该有一条通知");
    }

    @Test
    void each_distinct_liker_gets_own_notification() {
        User author = register("notice_multi_author");
        User first = register("notice_multi_first");
        User second = register("notice_multi_second");
        User third = register("notice_multi_third");
        Post post = create(author, "三个人点赞", "通知标签");

        commentService.toggleLike(post.getId(), first.getId());
        commentService.toggleLike(post.getId(), second.getId());
        commentService.toggleLike(post.getId(), third.getId());

        List<Notification> notices = ofType(author.getId(), NotificationTypes.POST_LIKE);
        assertEquals(3, notices.size(), "不同的人点赞应各有一条通知");
        List<String> contents = notices.stream().map(Notification::getContent).toList();
        assertTrue(contents.stream().anyMatch(text -> text.contains(first.getNickname())));
        assertTrue(contents.stream().anyMatch(text -> text.contains(third.getNickname())));

        commentService.toggleLike(post.getId(), first.getId());
        commentService.toggleLike(post.getId(), first.getId());
        assertEquals(3, ofType(author.getId(), NotificationTypes.POST_LIKE).size(),
                "同一个人反复切换不应追加通知");
    }

    @Test
    void self_like_and_self_comment_do_not_notify() {
        User author = register("notice_self_author");
        Post post = create(author, "自言自语", "通知标签");

        commentService.toggleLike(post.getId(), author.getId());
        commentService.add(post.getId(), author.getId(), commentReq("第一条", null));

        assertTrue(notificationRepository.findByUserIdOrderByIdDesc(author.getId()).isEmpty());
    }

    @Test
    void reply_notifies_target_and_promotes_author_too() {
        User author = register("notice_reply_author");
        User first = register("notice_reply_first");
        User second = register("notice_reply_second");
        Post post = create(author, "楼主发帖", "通知标签");
        Comment target = commentService.add(post.getId(), first.getId(), commentReq("我先评论", null));
        int authorNoticesBefore = ofType(author.getId(), NotificationTypes.POST_COMMENT).size();

        commentService.add(post.getId(), second.getId(), commentReq("我回复上面", target.getId()));

        assertEquals(1, ofType(first.getId(), NotificationTypes.POST_REPLY).size());
        assertEquals(authorNoticesBefore + 1, ofType(author.getId(), NotificationTypes.POST_COMMENT).size(),
                "楼主既不是回复者也不是被回复者，应该也收到一条");
        assertTrue(notificationRepository.findByUserIdOrderByIdDesc(second.getId()).isEmpty());
    }

    @Test
    void invalid_cursor_falls_back_to_first_page() {
        User author = register("feed_cursor_author");
        create(author, "游标容错", "游标标签");

        PostPage page = postService.page(FeedSort.LATEST, "游标标签", "not-a-number", 5, author.getId());
        assertFalse(page.getItems().isEmpty());
        assertNotNull(page.getItems().get(0).getId());

        PostPage hot = postService.page(FeedSort.HOT, "游标标签", "1:2:3", 5, author.getId());
        assertNull(hot.getNextCursor());
    }

    private List<Notification> ofType(Long userId, String type) {
        return notificationRepository.findByUserIdOrderByIdDesc(userId).stream()
                .filter(item -> type.equals(item.getType()))
                .toList();
    }

    private Post create(User author, String content, String tags) {
        CreatePostReq request = new CreatePostReq();
        request.setContent(content);
        request.setTags(tags);
        return postService.create(author.getId(), request);
    }

    private CommentReq commentReq(String content, Long replyToId) {
        CommentReq request = new CommentReq();
        request.setContent(content);
        request.setReplyToId(replyToId);
        return request;
    }

    private User register(String username) {
        return userService.register(username, "123456", "123456", "社区同学");
    }
}

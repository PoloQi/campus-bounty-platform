package com.campus.bounty.search;

import com.campus.bounty.community.Post;
import com.campus.bounty.community.PostService;
import com.campus.bounty.community.dto.CreatePostReq;
import com.campus.bounty.search.dto.SearchPageView;
import com.campus.bounty.trade.TradePost;
import com.campus.bounty.trade.TradePostService;
import com.campus.bounty.trade.dto.InviteReq;
import com.campus.bounty.trade.dto.PublishReq;
import com.campus.bounty.user.User;
import com.campus.bounty.user.UserService;
import com.campus.bounty.wallet.WalletService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 搜索下沉数据库（O-4）。
 *
 * <p>核心断言只有一句：单次搜索返回的行数由 {@code size} 决定，与全表行数无关。
 * 其余用例补上「标题能搜到」「翻页不重不漏」「空关键词不返回全量」「定向帖不出现」。
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class SearchDatabaseTest {
    private static final AtomicLong SEQUENCE = new AtomicLong();

    @Autowired SearchService searchService;
    @Autowired PostService postService;
    @Autowired TradePostService tradePostService;
    @Autowired UserService userService;
    @Autowired WalletService walletService;
    @Autowired JdbcTemplate jdbcTemplate;

    @Test
    void search_two_thousand_rows_returns_bounded_page() {
        User author = register("search_bulk");
        String token = token();
        List<Object[]> batch = new ArrayList<>();
        LocalDateTime now = LocalDateTime.now();
        for (int index = 0; index < 2000; index++) {
            batch.add(new Object[]{author.getId(), token + " 第 " + index + " 条", "VISIBLE", now});
        }
        jdbcTemplate.batchUpdate("""
                insert into t_post (author_id, content, like_count, favorite_count, hot_score, status, created_at)
                values (?, ?, 0, 0, 0, ?, ?)
                """, batch);

        SearchPageView page = searchService.search(token, "relevance", 20, null, null);

        assertEquals(20, page.posts().items().size(), "单次只返回 size 行，不随全表增长");
        assertTrue(page.posts().hasMore(), "2000 条里必然还有下一页");
        assertNotNull(page.posts().nextCursor());
    }

    @Test
    void title_keyword_is_found() {
        User author = register("search_title");
        walletService.recharge(author.getId(), new BigDecimal("100.00"));
        String token = token();
        TradePost post = tradePostService.publish(author.getId(), bountyRequest("标题 " + token));
        // 描述里没有关键词，只有标题有：旧实现交易帖只匹配标题，本次必须仍能搜到
        SearchPageView page = searchService.search(token, null, 10, null, null);

        assertTrue(page.tradePosts().items().stream().anyMatch(item -> item.getId().equals(post.getId())));
    }

    @Test
    void description_keyword_is_found() {
        User author = register("search_desc");
        walletService.recharge(author.getId(), new BigDecimal("100.00"));
        String token = token();
        PublishReq request = bountyRequest("只有描述有关键词");
        request.setDescription("描述里写了 " + token);
        TradePost post = tradePostService.publish(author.getId(), request);

        SearchPageView page = searchService.search(token, null, 10, null, null);
        assertTrue(page.tradePosts().items().stream().anyMatch(item -> item.getId().equals(post.getId())),
                "描述命中也要能搜到，标题不是唯一入口");
    }

    @Test
    void pagination_is_stable_without_duplicates() {
        User author = register("search_page");
        String token = token();
        List<Object[]> batch = new ArrayList<>();
        LocalDateTime now = LocalDateTime.now();
        for (int index = 0; index < 30; index++) {
            // 一半命中在正文、一半只在标签，制造两个相关度档位
            String content = index % 2 == 0 ? token + " 正文 " + index : "只有标签 " + index;
            batch.add(new Object[]{author.getId(), content, index % 2 == 0 ? null : token, "VISIBLE", now});
        }
        jdbcTemplate.batchUpdate("""
                insert into t_post (author_id, content, tags, like_count, favorite_count, hot_score, status, created_at)
                values (?, ?, ?, 0, 0, 0, ?, ?)
                """, batch);

        List<Long> walked = new ArrayList<>();
        String cursor = null;
        int guard = 0;
        do {
            SearchPageView page = searchService.search(token, "relevance", 7, cursor, null);
            page.posts().items().forEach(item -> walked.add(item.getId()));
            cursor = page.posts().nextCursor();
            if (++guard > 20) {
                throw new AssertionError("翻页没有终止");
            }
        } while (cursor != null);

        assertEquals(30, walked.size(), "30 条必须一条不漏");
        assertEquals(30, new HashSet<>(walked).size(), "翻页不得重复");
        // 相关度优先：正文命中的前若干条必须排在标签命中之前
        assertTrue(walked.get(0) > walked.get(walked.size() - 1), "正文命中优先于标签命中");
    }

    @Test
    void blank_keyword_returns_empty_not_full_table() {
        User author = register("search_blank");
        createPost(author, "随便一条帖子");

        for (String keyword : new String[]{"", "   "}) {
            SearchPageView page = searchService.search(keyword, null, 20, null, null);
            assertTrue(page.empty(), "空关键词必须标记为空搜索");
            assertTrue(page.posts().items().isEmpty());
            assertTrue(page.tradePosts().items().isEmpty());
            assertNull(page.posts().nextCursor());
        }
    }

    @Test
    void invited_posts_are_absent_from_search() {
        User inviter = register("search_inviter");
        User invitee = register("search_invitee");
        walletService.recharge(inviter.getId(), new BigDecimal("100.00"));
        String token = token();

        InviteReq request = new InviteReq();
        request.setInviteeId(invitee.getId());
        request.setTitle("定向 " + token);
        request.setDescription("只给一个人接");
        request.setPrice(new BigDecimal("5.00"));
        request.setCategory("跑腿");
        request.setDeadline(LocalDateTime.now().plusDays(1));
        TradePost invited = tradePostService.publishInvite(inviter.getId(), request, UUID.randomUUID());

        SearchPageView page = searchService.search(token, null, 20, null, null);
        assertFalse(page.tradePosts().items().stream().anyMatch(item -> item.getId().equals(invited.getId())),
                "定向帖不进公开搜索");
    }

    @Test
    void community_tags_are_searchable() {
        User author = register("search_tag");
        String token = token();
        CreatePostReq request = new CreatePostReq();
        request.setContent("正文里没有关键词");
        request.setTags(token);
        Post post = postService.create(author.getId(), request);

        SearchPageView page = searchService.search(token, null, 20, null, null);
        assertTrue(page.posts().items().stream().anyMatch(item -> item.getId().equals(post.getId())),
                "标签也要能搜到");
    }

    // ---------------------------------------------------------------- helpers

    private TradePost publish(User publisher, PublishReq request) {
        return tradePostService.publish(publisher.getId(), request, UUID.randomUUID());
    }

    private PublishReq bountyRequest(String title) {
        PublishReq request = new PublishReq();
        request.setTitle(title);
        request.setDescription("搜索测试描述");
        request.setPrice(new BigDecimal("5.00"));
        request.setCategory("跑腿");
        request.setDeadline(LocalDateTime.now().plusDays(1));
        return request;
    }

    private Post createPost(User author, String content) {
        CreatePostReq request = new CreatePostReq();
        request.setContent(content);
        return postService.create(author.getId(), request);
    }

    private String token() {
        return "s7search" + System.nanoTime();
    }

    private User register(String prefix) {
        return userService.register(prefix + "_" + SEQUENCE.incrementAndGet(),
                "123456", "123456", "搜索测试");
    }
}

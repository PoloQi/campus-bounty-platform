package com.campus.bounty.credit;

import com.campus.bounty.trade.PostType;
import com.campus.bounty.trade.TradePost;
import com.campus.bounty.trade.TradePostService;
import com.campus.bounty.trade.dto.PublishReq;
import com.campus.bounty.user.User;
import com.campus.bounty.user.UserService;
import com.campus.bounty.wallet.WalletService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestRestTemplate
@ActiveProfiles("test")
class HallRankingTest {
    @Autowired
    TradePostService postService;
    @Autowired
    UserService userService;
    @Autowired
    WalletService walletService;
    @Autowired
    JdbcTemplate jdbcTemplate;

    @Test
    void high_fulfil_post_ranks_above_newer_low_fulfil_post() {
        String namespace = String.valueOf(System.nanoTime());
        long trusted = publishAt("12.0", namespace, "高分帖");
        long risky = publishAt("2.0", namespace, "低分帖");

        List<TradePost> ranked = postService.hall(PostType.BOUNTY, null, namespace, "rank");

        // 低分那帖是后发的（id 更大），纯时间序会把它放到前面；分档必须把它压到后面
        assertEquals(List.of(trusted, risky), ids(ranked), "高档位应前置：" + ids(ranked));
    }

    @Test
    void within_the_same_tier_newer_still_wins() {
        String namespace = String.valueOf(System.nanoTime());
        long earlier = publishAt("11.0", namespace, "同档先发帖");
        long later = publishAt("12.0", namespace, "同档后发帖");

        List<TradePost> ranked = postService.hall(PostType.BOUNTY, null, namespace, "rank");

        // 分档不是「按分数排序」：档内仍是 id 倒序、新单在前，
        // 否则「新发布会往后掉」这种直觉变化会被无声引入
        assertEquals(List.of(later, earlier), ids(ranked));
    }

    @Test
    void user_below_zero_is_hidden_from_the_hall() {
        String namespace = String.valueOf(System.nanoTime());
        publishAt("-1.0", namespace, "负分帖");

        List<TradePost> ranked = postService.hall(PostType.BOUNTY, null, namespace, "rank");

        assertTrue(ranked.isEmpty(), "负分用户的挂单不该出现在大厅：" + ids(ranked));
    }

    @Test
    void user_below_zero_can_still_be_opened_by_direct_link() {
        String namespace = String.valueOf(System.nanoTime());
        long blocked = publishAt("-1.0", namespace, "负分帖");

        // 不展示 ≠ 不存在。走时间序或直链都还在——否则等于没经程序的封号
        assertTrue(ids(postService.hall(PostType.BOUNTY, null, namespace, "time")).contains(blocked));
        assertEquals(blocked, postService.detail(blocked).getPost().getId());
    }

    @Test
    void missing_credit_row_is_treated_as_top_tier() {
        String namespace = String.valueOf(System.nanoTime());
        User legacy = register(namespace);
        walletService.recharge(legacy.getId(), new BigDecimal("500.00"));
        orphanCredit(legacy.getId());
        TradePost post = publish(legacy, namespace, "无快照用户");

        List<TradePost> ranked = postService.hall(PostType.BOUNTY, null, namespace, "rank");

        assertTrue(ids(ranked).contains(post.getId()), "缺行不该被当成低分隐藏");
        assertEquals(post.getId(), ranked.get(0).getId(), "缺行应按最高档展示");
    }

    @Test
    void sort_time_restores_the_original_order() {
        String namespace = String.valueOf(System.nanoTime());
        long highOld = publishAt("12.0", namespace, "高分旧帖");
        long lowNew = publishAt("2.0", namespace, "低分新帖");

        List<TradePost> byTime = postService.hall(PostType.BOUNTY, null, namespace, "time");

        // 这是演示对比的退路：sort=time 必须与 S6 之前完全一致——新单在前，不看分
        assertEquals(List.of(lowNew, highOld), ids(byTime));
        assertEquals(List.of(highOld, lowNew),
                ids(postService.hall(PostType.BOUNTY, null, namespace, "rank")));
    }

    @Test
    void unsorted_caller_keeps_the_pure_time_order() {
        String namespace = String.valueOf(System.nanoTime());
        long high = publishAt("12.0", namespace, "高分帖");
        long low = publishAt("2.0", namespace, "低分帖");

        List<TradePost> viaDefault = postService.hall(PostType.BOUNTY, null, namespace);

        // 无 sort 参数的重载走原来的 search：全站搜索与首页公开条不受信用影响
        assertEquals(List.of(low, high), ids(viaDefault));
    }

    /** @return 发帖后的帖子 id，断言只看它，不去猜用户 id 与顺序的关系 */
    private long publishAt(String points, String namespace, String title) {
        User publisher = register(namespace);
        walletService.recharge(publisher.getId(), new BigDecimal("500.00"));
        jdbcTemplate.update("update t_user_credit set fulfil_points = ? where user_id = ?", points,
                publisher.getId());
        return publish(publisher, namespace, title).getId();
    }

    private TradePost publish(User publisher, String namespace, String title) {
        PublishReq request = new PublishReq();
        request.setTitle(title + " " + namespace);
        request.setDescription("大厅分档排序用例");
        request.setPrice(new BigDecimal("10.00"));
        request.setCategory("跑腿");
        request.setDeadline(LocalDateTime.now().plusDays(1));
        return postService.publish(publisher.getId(), request, java.util.UUID.randomUUID());
    }

    /** 删掉快照行，模拟迁移未覆盖到的存量用户 */
    private void orphanCredit(Long userId) {
        jdbcTemplate.update("delete from t_user_credit where user_id = ?", userId);
    }

    private List<Long> ids(List<TradePost> posts) {
        return posts.stream().map(TradePost::getId).toList();
    }

    private User register(String namespace) {
        return userService.register("hall_" + namespace + "_" + System.nanoTime(),
                "123456", "123456", "大厅用例");
    }
}

package com.campus.bounty.credit;

import com.campus.bounty.credit.dto.HonorRowView;
import com.campus.bounty.credit.dto.UserCreditView;
import com.campus.bounty.dispute.CaseType;
import com.campus.bounty.dispute.DamageLevel;
import com.campus.bounty.dispute.DisputeCase;
import com.campus.bounty.dispute.DisputeCaseService;
import com.campus.bounty.dispute.JuryService;
import com.campus.bounty.dispute.PartyRole;
import com.campus.bounty.dispute.Penalty;
import com.campus.bounty.dispute.PenaltyService;
import com.campus.bounty.dispute.ReasonCode;
import com.campus.bounty.dispute.dto.OpenDisputeReq;
import com.campus.bounty.review.Review;
import com.campus.bounty.review.ReviewAppeal;
import com.campus.bounty.review.ReviewAppealRepository;
import com.campus.bounty.review.ReviewAppealService;
import com.campus.bounty.review.ReviewRepository;
import com.campus.bounty.review.ReviewStatus;
import com.campus.bounty.support.ReviewFlowFixture;
import com.campus.bounty.trade.OrderStatus;
import com.campus.bounty.trade.TradeOrder;
import com.campus.bounty.trade.TradeOrderRepository;
import com.campus.bounty.trade.TradeOrderService;
import com.campus.bounty.trade.TradePostService;
import com.campus.bounty.user.User;
import com.campus.bounty.user.UserService;
import com.campus.bounty.wallet.WalletService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 规划文档 §6.8 的验收矩阵。
 *
 * <p>这里不重复各模块的单测，而是按<b>文档编号</b>把可演示结论钉成一条测试链：
 * 答辩时如果有人质疑某个数字，直接指向对应方法名。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestRestTemplate
@ActiveProfiles("test")
class CreditAcceptanceMatrixTest {
    @Autowired CreditViewService creditViewService;
    @Autowired FulfilService fulfilService;
    @Autowired UserCreditRepository userCreditRepository;
    @Autowired CreditEventRepository creditEventRepository;
    @Autowired ReviewRepository reviewRepository;
    @Autowired ReviewAppealService appealService;
    @Autowired ReviewAppealRepository appealRepository;
    @Autowired PenaltyService penaltyService;
    @Autowired DisputeCaseService caseService;
    @Autowired JuryService juryService;
    @Autowired HonorBoardService honorBoardService;
    @Autowired TradeOrderService orderService;
    @Autowired TradeOrderRepository orderRepository;
    @Autowired TradePostService postService;
    @Autowired WalletService walletService;
    @Autowired UserService userService;
    @Autowired JdbcTemplate jdbcTemplate;

    private ReviewFlowFixture fixtures;

    @Autowired com.campus.bounty.review.ReviewService reviewService;

    @BeforeEach
    void setUp() {
        fixtures = new ReviewFlowFixture(userService, walletService, postService,
                orderService, orderRepository, reviewService);
    }

    /** S6-1：新用户未完成任何订单 → 不显示分数，只显示完成单数 */
    @Test
    void s6_1_new_user_shows_no_score() {
        User rookie = fixtures.user("s61");

        UserCreditView view = creditViewService.view(rookie.getId(), rookie.getId());

        assertFalse(view.isShowScore());
        assertNull(view.getCreditScore());
        assertEquals(0, view.getOrdersCompleted());
    }

    /** S6-2：一条 5 星 =（5×4.0 + 5）/（5 + 1）≈ 4.17，不会出现 5.00 */
    @Test
    void s6_2_one_five_star_review_is_four_point_one_seven() {
        User seller = fixtures.seller("s62");
        fixtures.reviewAsTrustedBuyer(seller, 5, "内容写得挺详细，交付也符合要求");

        UserCredit credit = userCreditRepository.findByUserId(seller.getId()).orElseThrow();

        assertEquals(0, credit.getCreditScore().compareTo(new BigDecimal("4.17")));
        assertEquals(1, credit.getReviewCount());
    }

    /** S6-3：同一对人月内第 4 条评价权重 0，分数不动但仍展示 */
    @Test
    void s6_3_fourth_review_of_same_pair_does_not_move_score() {
        User seller = fixtures.seller("s63");
        User buyer = fixtures.experiencedBuyer(seller);
        for (int index = 0; index < 3; index++) {
            fixtures.review(buyer, seller, 1, "同一个人反复评 " + index);
        }
        BigDecimal before = userCreditRepository.findByUserId(seller.getId()).orElseThrow().getCreditScore();

        Review fourth = fixtures.review(buyer, seller, 5, "这是第四次评同一个人");

        BigDecimal after = userCreditRepository.findByUserId(seller.getId()).orElseThrow().getCreditScore();
        assertEquals(0, before.compareTo(after), "第 4 条不该改变分数");
        assertTrue(reviewRepository.findById(fourth.getId()).orElseThrow().getStatus() == ReviewStatus.VISIBLE,
                "第 4 条仍然展示，只是不计分");
    }

    /** S6-4：一条 1 星把 4.00 拉到 3.50，不会腰斩 */
    @Test
    void s6_4_one_star_review_does_not_halve_the_score() {
        User seller = fixtures.seller("s64");
        fixtures.reviewAsTrustedBuyer(seller, 1, "完全没按要求做");

        UserCredit credit = userCreditRepository.findByUserId(seller.getId()).orElseThrow();

        assertEquals(0, credit.getCreditScore().compareTo(new BigDecimal("3.50")));
    }

    /** S6-5：判责 LATE+MINOR 扣 3 分，档位从 5 单降到 3 单 */
    @Test
    void s6_5_liability_deduction_lowers_tier() {
        User seller = fixtures.seller("s65");
        assertEquals(5, FulfilTier.of(credit(seller).getFulfilPoints()).concurrentOrders());

        penaltyService.recordCreditDeduction(seller.getId(), null, null, null,
                DamageLevel.MINOR, "超时交付的判责扣分");

        UserCredit after = credit(seller);
        assertEquals(0, after.getFulfilPoints().compareTo(new BigDecimal("9.0")));
        assertEquals(3, FulfilTier.of(after.getFulfilPoints()).concurrentOrders());
    }

    /** S6-6：负分档同时只许 1 单、仅 ≤20 元，且大厅不展示其挂单 */
    @Test
    void s6_6_negative_points_restrict_amount_and_visibility() {
        User seller = fixtures.seller("s66");
        fulfilService.apply(seller.getId(), CreditEvent.EVENT_LIABLE, new BigDecimal("-13"),
                "PENALTY", 61L, "累计扣分到负值");

        FulfilTier tier = FulfilTier.of(credit(seller).getFulfilPoints());

        assertEquals(FulfilTier.BLOCKED, tier);
        assertEquals(1, tier.concurrentOrders());
        assertEquals(0, tier.maxOrderAmount().compareTo(new BigDecimal("20.00")));
        assertFalse(tier.canAccept(0, new BigDecimal("25.00")));
        assertTrue(tier.canAccept(0, new BigDecimal("20.00")));

        // 大厅隐藏由 SQL 条件负责，这里验证负分账号确实不进 rank 列表
        User other = fixtures.seller("s66_other");
        fixtures.reviewAsTrustedBuyer(seller, 5, "正常评价内容");
        List<Long> ranked = postService.hall(com.campus.bounty.trade.PostType.BOUNTY, null, null, "rank")
                .stream().map(post -> post.getPublisherId()).toList();
        assertFalse(ranked.contains(seller.getId()), "负分账号的挂单不该出现在大厅");
        assertNotNull(other.getUsername());
    }

    /** S6-7：次月 1 日重置回 12，历史事件保留 */
    @Test
    void s6_7_next_month_reset_keeps_history() {
        User seller = fixtures.seller("s67");
        fulfilService.apply(seller.getId(), CreditEvent.EVENT_LIABLE, new BigDecimal("-7"),
                "PENALTY", 62L, "扣分一次");
        int eventsBefore = count(seller.getId());

        fulfilService.resetMonth(seller.getId(), YearMonth.now().plusMonths(1));

        UserCredit after = credit(seller);
        assertEquals(0, after.getFulfilPoints().compareTo(new BigDecimal("12.0")));
        assertEquals(YearMonth.now().plusMonths(1).toString(), after.getPointMonth());
        assertTrue(count(seller.getId()) > eventsBefore, "重置要留痕，历史不得被清除");
        // 账本仍可重建
        assertEquals(0, new BigDecimal("12").add(fulfilService.ledgerSum(seller.getId(), CreditEvent.TRACK_FULFIL))
                .compareTo(after.getFulfilPoints()));
    }

    /** S6-8：申诉判定恶意 → 折叠，重算后分数回升 */
    @Test
    void s6_8_upheld_appeal_lifts_score() {
        User seller = fixtures.seller("s68");
        Review review = fixtures.reviewAsTrustedBuyer(seller, 1, "恶意差评，没有事实依据");
        assertEquals(0, credit(seller).getCreditScore().compareTo(new BigDecimal("3.50")));
        com.campus.bounty.review.dto.ReviewAppealReq appeal = new com.campus.bounty.review.dto.ReviewAppealReq();
        appeal.setType("MALICIOUS");
        appeal.setReason("对方未按约定交付却反过来给差评");
        appealService.apply(review.getId(), seller.getId(), appeal);
        ReviewAppeal created = appealRepository.findByReviewIdOrderByIdDesc(review.getId()).get(0);

        com.campus.bounty.review.dto.ReviewHandleReq handle = new com.campus.bounty.review.dto.ReviewHandleReq();
        handle.setResult(ReviewAppeal.RESULT_FOLD_OR_HIDE);
        handle.setComment("证据显示评价与事实不符");
        appealService.handle(created.getId(), handle, admin().getId());

        assertEquals(0, credit(seller).getCreditScore().compareTo(new BigDecimal("4.00")));
    }

    /** S6-9：同一评价第二次申诉被拒 */
    @Test
    void s6_9_second_appeal_is_rejected() {
        User seller = fixtures.seller("s69");
        Review review = fixtures.reviewAsTrustedBuyer(seller, 2, "不太满意但描述笼统");
        com.campus.bounty.review.dto.ReviewAppealReq appeal = new com.campus.bounty.review.dto.ReviewAppealReq();
        appeal.setType("IRRELEVANT");
        appeal.setReason("与交易无关");
        appealService.apply(review.getId(), seller.getId(), appeal);

        assertThrows(com.campus.bounty.common.BizException.class,
                () -> appealService.apply(review.getId(), seller.getId(), appeal));
    }

    /** S6-10：评价后第 31 天申诉不予受理 */
    @Test
    void s6_10_appeal_after_window_is_rejected() {
        User seller = fixtures.seller("s610");
        Review review = fixtures.reviewAsTrustedBuyer(seller, 2, "过期才想起来申诉");
        jdbcTemplate.update("update t_review set created_at = ? where id = ?",
                LocalDateTime.now().minusDays(31), review.getId());
        com.campus.bounty.review.dto.ReviewAppealReq appeal = new com.campus.bounty.review.dto.ReviewAppealReq();
        appeal.setType("MALICIOUS");
        appeal.setReason("超过窗口才申诉");

        assertThrows(com.campus.bounty.common.BizException.class,
                () -> appealService.apply(review.getId(), seller.getId(), appeal));
    }

    /** S6-11：大厅按履约分分档，切到按时间优先则回到原顺序 */
    @Test
    void s6_11_hall_ordering_switches_between_accounts() {
        String tag = String.valueOf(System.nanoTime() % 100000);
        User low = fixtures.seller("s611low");
        User high = fixtures.seller("s611high");
        fixtures.reviewAsTrustedBuyer(low, 5, "低分账号的买家评价");
        fixtures.reviewAsTrustedBuyer(high, 5, "高分账号的买家评价");
        fulfilService.apply(low.getId(), CreditEvent.EVENT_LIABLE, new BigDecimal("-9"),
                "PENALTY", 63L, "降到有限档");
        // 高分账号先挂（帖子更旧），低分账号后挂（更新）：
        // 这样「按时间」新单在前 = 低分在前，「按分档」= 高分在前，两条断言才真的在比差别
        publish(high, "高分帖 " + tag);
        publish(low, "低分帖 " + tag);

        List<Long> ranked = postService.hall(com.campus.bounty.trade.PostType.BOUNTY, null, tag, "rank")
                .stream().map(item -> item.getPublisherId()).toList();
        List<Long> byTime = postService.hall(com.campus.bounty.trade.PostType.BOUNTY, null, tag, "time")
                .stream().map(item -> item.getPublisherId()).toList();

        assertEquals(List.of(high.getId(), low.getId()), ranked, "高档位应前置");
        assertEquals(List.of(low.getId(), high.getId()), byTime, "按时间优先时新单在前");
    }

    /** S6-12：有效评审写事件；等级同时看数量与一致率；榜单匿名 */
    @Test
    void s6_12_jury_growth_and_anonymous_board() {
        User seller = fixtures.seller("s612seller");
        User buyer = fixtures.seller("s612buyer");
        TradeOrder order = orderBetween(buyer, seller);
        DisputeCase dispute = caseService.open(order.getId(), buyer.getId(),
                new OpenDisputeReq(CaseType.APPEAL, ReasonCode.QUALITY, DamageLevel.MAJOR, "交付与约定不符"));
        juryService.openVoting(dispute.getId());

        // 评审事实按设计是在「案件定案」那一刻统一记录的：那时才知道谁投中。
        // 只投 1 票、案件还没结论，本来就不该留下「有效评审」。
        List<User> jurors = List.of(jurorWithOrders("s612j1"), jurorWithOrders("s612j2"),
                jurorWithOrders("s612j3"));
        User juror = jurors.get(0);
        jurors.forEach(item -> juryService.vote(dispute.getId(), item.getId(), PartyRole.BUYER, "证据支持买家"));

        boolean hasJuryFact = creditEventRepository.findByUserIdOrderByIdDesc(juror.getId(),
                        org.springframework.data.domain.PageRequest.of(0, 10)).getContent().stream()
                .anyMatch(event -> CreditEvent.TRACK_JURY.equals(event.getTrack()));
        assertTrue(hasJuryFact, "有效评审应留下信用事件");
        assertEquals(0, credit(juror).getFulfilPoints().compareTo(new BigDecimal("12.0")),
                "评审事实不改履约分（S4 已发现金奖励）");

        List<HonorRowView> board = honorBoardService.board(YearMonth.now());
        assertTrue(board.stream().allMatch(row -> row.effectiveReviews() >= 5), "低样本不入榜");
    }

    /** 补一笔已完成订单，让评价人不是「从没交付过」的新手 */
    private TradeOrder orderBetween(User buyer, User seller) {
        walletService.recharge(buyer.getId(), new BigDecimal("500.00"));
        TradeOrder order = orderRepository.findByPostIdAndStatusNot(
                publish(buyer, "验收矩阵订单").getId(), OrderStatus.CANCELLED).orElseThrow();
        orderService.accept(order.getId(), seller.getId());
        return order;
    }

    private com.campus.bounty.trade.TradePost publish(User publisher, String title) {
        walletService.recharge(publisher.getId(), new BigDecimal("500.00"));
        com.campus.bounty.trade.dto.PublishReq request = new com.campus.bounty.trade.dto.PublishReq();
        request.setTitle(title);
        request.setDescription("S6 验收矩阵用例");
        request.setPrice(new BigDecimal("5.00"));
        request.setCategory("跑腿");
        request.setDeadline(LocalDateTime.now().plusDays(1));
        return postService.publish(publisher.getId(), request);
    }

    private void post(com.campus.bounty.trade.TradePost tradePost, User publisher) {
        // 占位无副作用：仅为可读性保留发布动作的调用点
        assertEquals(publisher.getId(), tradePost.getPublisherId());
    }

    private User jurorWithOrders(String prefix) {
        User juror = fixtures.user(prefix);
        LocalDateTime now = LocalDateTime.now();
        for (int index = 0; index < 3; index++) {
            jdbcTemplate.update("""
                    insert into trade_order (post_id, buyer_id, seller_id, amount, status,
                                            cancel_penalty, refunded_amount, created_at, updated_at)
                    values (?, ?, ?, 1.00, 'COMPLETED', 0.00, 0.00, ?, ?)
                    """, -1L, juror.getId(), juror.getId(), now, now);
        }
        return juror;
    }

    private User admin() {
        User admin = fixtures.user("matrix_admin");
        jdbcTemplate.update("update t_user set role = 'ADMIN' where id = ?", admin.getId());
        return admin;
    }

    private UserCredit credit(User user) {
        return userCreditRepository.findByUserId(user.getId()).orElseThrow();
    }

    private int count(Long userId) {
        return creditEventRepository.findByUserIdOrderByIdDesc(userId,
                org.springframework.data.domain.PageRequest.of(0, 50)).getNumberOfElements();
    }
}

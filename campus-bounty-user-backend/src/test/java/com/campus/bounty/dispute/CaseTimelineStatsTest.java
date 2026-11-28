package com.campus.bounty.dispute;

import com.campus.bounty.dispute.dto.CaseListRow;
import com.campus.bounty.dispute.dto.CaseStatsView;
import com.campus.bounty.dispute.dto.CaseTimelineView;
import com.campus.bounty.dispute.dto.EvidenceReq;
import com.campus.bounty.dispute.dto.OpenDisputeReq;
import com.campus.bounty.trade.OrderStatus;
import com.campus.bounty.trade.TradeOrder;
import com.campus.bounty.trade.TradeOrderRepository;
import com.campus.bounty.trade.TradeOrderService;
import com.campus.bounty.trade.TradePost;
import com.campus.bounty.trade.TradePostService;
import com.campus.bounty.trade.dto.PublishReq;
import com.campus.bounty.user.User;
import com.campus.bounty.user.UserRepository;
import com.campus.bounty.user.UserService;
import com.campus.bounty.wallet.WalletService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 管理端读模型：时间线、队列、脱敏。
 *
 * <p>这三个用例考的是同一件事——管理员看到的信息必须"够用但不越界"：
 * 时间线要完整到能复盘，队列要只列该处理的，队列行不能带出当事人身份。
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class CaseTimelineStatsTest {
    @Autowired CaseTimelineService timelineService;
    @Autowired DisputeCaseService caseService;
    @Autowired DisputeCaseRepository caseRepository;
    @Autowired VerdictService verdictService;
    @Autowired TradePostService postService;
    @Autowired TradeOrderService orderService;
    @Autowired TradeOrderRepository orderRepository;
    @Autowired WalletService walletService;
    @Autowired UserService userService;
    @Autowired UserRepository userRepository;
    @Autowired JdbcClient jdbc;
    @Autowired CaseStatsService caseStatsService;
    @Autowired VerdictRepository verdictRepository;
    @Autowired VerdictAppealRepository appealRepository;
    @Autowired PenaltyRepository penaltyRepository;
    @Autowired VerdictAppealService appealService;

    @Test
    void timeline_contains_accept_evidence_verdict_and_close() {
        Scene scene = openCase("时间线", "10.00");
        caseService.submitEvidence(scene.dispute().getId(), scene.buyer.getId(),
                new EvidenceReq(EvidenceType.STATEMENT, 1, "货不对板，附截图", null));
        // 带判责事实出单：只有这样执行后才会落一条信用扣分，时间线才有处罚事件可看
        verdictService.create(scene.dispute().getId(), VerdictSource.ADMIN,
                new BigDecimal("5.00"), new BigDecimal("5.00"), ReasonCode.QUALITY,
                "质量问题，退一半", admin().getId(),
                new VerdictFacts(Liability.SELLER, DamageLevel.MAJOR, "QUALITY_MAJOR", 1,
                        new BigDecimal("0.50")));
        Long verdictId = caseRepository.findById(scene.dispute().getId()).orElseThrow().getVerdictId();
        verdictService.review(verdictId, secondAdmin("tl_reviewer").getId());
        verdictService.execute(verdictId, admin().getId());

        CaseTimelineView view = timelineService.timeline(scene.dispute().getId());
        List<String> types = view.events().stream().map(CaseTimelineView.Event::type).toList();

        assertTrue(types.contains("CASE_OPENED"), "受理事件缺失：" + types);
        assertTrue(types.contains("EVIDENCE"), "举证事件缺失：" + types);
        assertTrue(types.contains("VERDICT_CREATED"), "裁决生成缺失：" + types);
        // 信用扣分来自执行后的处罚事件，MAJOR 会扣 6 分
        assertTrue(types.contains("PENALTY"), "处罚事件缺失：" + types);
        assertTrue(types.contains("CASE_CLOSED"), "结案事件缺失：" + types);
        assertTrue(view.events().stream().anyMatch(event ->
                        "EVIDENCE".equals(event.type()) && event.title().contains("第 1 轮")),
                "举证要标出轮次，否则补强证据和首发证据分不清");
        // 事件必须按时间升序
        for (int index = 1; index < view.events().size(); index++) {
            assertFalse(view.events().get(index).at().isBefore(view.events().get(index - 1).at()),
                    "时间线未按时间排序：" + types);
        }
    }

    @Test
    void pending_queue_includes_l3_evidence_but_not_l2_evidence() {
        Scene l2 = openCase("小额举证中", "10.00");
        Scene l3 = openCase("大额举证中", "600.00");
        assertEquals(CaseStage.L2, caseRepository.findById(l2.dispute().getId()).orElseThrow().getStage());
        assertEquals(CaseStage.L3, caseRepository.findById(l3.dispute().getId()).orElseThrow().getStage());

        List<Long> pendingIds = timelineService.queue("pending").stream().map(CaseListRow::id).toList();

        assertTrue(pendingIds.contains(l3.dispute().getId()), "L3 举证案件不会自动开小法庭，必须进待处理队列");
        assertFalse(pendingIds.contains(l2.dispute().getId()), "L2 举证案件由定时任务接管，不该占用管理端队列");
    }

    @Test
    void evidence_and_voting_queues_filter_by_status() {
        Scene scene = openCase("队列分组", "10.00");

        assertTrue(timelineService.queue("evidence").stream()
                .anyMatch(row -> row.id().equals(scene.dispute().getId())));
        assertTrue(timelineService.queue("voting").stream()
                .noneMatch(row -> row.id().equals(scene.dispute().getId())));
    }

    @Test
    void case_list_row_never_exposes_user_ids() {
        Scene scene = openCase("脱敏", "10.00");
        CaseListRow row = timelineService.queue("evidence").stream()
                .filter(item -> item.id().equals(scene.dispute().getId()))
                .findFirst().orElseThrow();

        // record 的组件就是 Jackson 的输出字段，直接审组件比审 JSON 更严格：
        // 值为 null 的字段在 JSON 里会被省略，用 JSON 断言会漏掉"字段存在但本次为空"
        List<String> fields = Arrays.stream(CaseListRow.class.getRecordComponents())
                .map(java.lang.reflect.RecordComponent::getName).toList();

        assertFalse(fields.contains("appellantId"), "队列行不得下发当事人 id：" + fields);
        assertFalse(fields.contains("respondentId"), "队列行不得下发当事人 id：" + fields);
        assertTrue(fields.contains("amount"), "金额要下发，队列排序和判断优先级都靠它");
        assertEquals(scene.orderId, row.orderId());
    }


    // ---- S5-11 判责统计 ----

    @Test
    void stats_count_seller_liability_late_and_overturn() {
        resetCaseData();
        CaseRecord sellerLiable = executedCase("统计-卖家担责", ReasonCode.QUALITY, DamageLevel.MAJOR,
                "QUALITY_MAJOR", Liability.SELLER, new BigDecimal("0.50"));
        CaseRecord buyerLiable = executedCase("统计-买家担责", ReasonCode.NO_SHOW, DamageLevel.MODERATE,
                "NO_SHOW_BUYER", Liability.BUYER, new BigDecimal("0.80"));
        // 一件逾期未答辩
        DisputeCase late = caseRepository.findById(buyerLiable.caseId()).orElseThrow();
        late.setLateRespond(true);
        caseRepository.saveAndFlush(late);

        CaseStatsView stats = caseStatsService.stats();

        assertEquals(2, stats.getTotalCases());
        assertEquals(2, stats.getExecutedVerdicts());
        assertEquals(50.0, stats.getSellerLiableRate(), 0.01, "1/2 卖家担责");
        assertEquals(50.0, stats.getLateRespondRate(), 0.01, "1/2 逾期");
        assertEquals(0.0, stats.getOverturnRate(), 0.01, "还没有复核改判");
        assertEquals(1L, stats.getByReason().get("QUALITY"));
        assertEquals(1L, stats.getByReason().get("NO_SHOW"));
    }

    @Test
    void overturn_rate_counts_overturned_over_executed() {
        resetCaseData();
        CaseRecord first = executedCase("统计-改判", ReasonCode.QUALITY, DamageLevel.MAJOR,
                "QUALITY_MAJOR", Liability.SELLER, new BigDecimal("0.50"));
        executedCase("统计-未改判", ReasonCode.NO_SHOW, DamageLevel.MODERATE,
                "NO_SHOW_BUYER", Liability.BUYER, new BigDecimal("0.80"));

        VerdictAppeal appeal = appealService.apply(first.verdictId(), first.buyer().getId(),
                "判轻了", null);
        appealService.handle(appeal.getId(), secondAdmin("stats_judge").getId(),
                new VerdictAppealService.AppealDecision(VerdictAppealResult.OVERTURNED,
                        new BigDecimal("5.00"), new BigDecimal("5.00"),
                        DamageLevel.MAJOR, Liability.SELLER, "QUALITY_MAJOR", "改判退一半"));

        CaseStatsView stats = caseStatsService.stats();

        // 原单被标为 SUPERSEDED 后不再计入"已执行"，分母是改判单 + 另一件未改判的案件
        assertEquals(2, stats.getExecutedVerdicts());
        assertEquals(1, stats.getOverturnedAppeals());
        assertEquals(50.0, stats.getOverturnRate(), 0.01);
    }

    @Test
    void empty_denominator_returns_zero_instead_of_nan() {
        resetCaseData();

        CaseStatsView stats = caseStatsService.stats();

        assertEquals(0, stats.getTotalCases());
        assertEquals(0.0, stats.getSellerLiableRate(), 0.001);
        assertEquals(0.0, stats.getLateRespondRate(), 0.001);
        assertEquals(0.0, stats.getOverturnRate(), 0.001);
        assertTrue(stats.getByReason().isEmpty());
    }

    /**
     * 统计是全局口径，而有些用例（如 DisputeFlowTest）不走事务、数据会落库。
     * 这里在事务内清空后造数据，测试结束回滚——既能断言精确比率，又不影响别人。
     */
    private void resetCaseData() {
        penaltyRepository.deleteAllInBatch();
        appealRepository.deleteAllInBatch();
        verdictRepository.deleteAllInBatch();
        caseRepository.deleteAllInBatch();
    }

    private record CaseRecord(Long caseId, Long verdictId, User buyer, User seller) {
    }

    /** 造一件已执行裁决的案件 */
    private CaseRecord executedCase(String title, ReasonCode reason, DamageLevel damage,
                                    String ruleCode, Liability liability, BigDecimal ratio) {
        Scene scene = openCase(title, "10.00", reason, damage);
        User creator = admin();
        User reviewer = secondAdmin("stats_reviewer");
        BigDecimal refund = new BigDecimal("10.00").multiply(ratio).setScale(2, java.math.RoundingMode.HALF_UP);
        Verdict verdict = verdictService.create(scene.dispute().getId(), VerdictSource.ADMIN,
                new BigDecimal("10.00").subtract(refund), refund, reason, "统计用例", creator.getId(),
                new VerdictFacts(liability, damage, ruleCode, 1, ratio));
        verdictService.review(verdict.getId(), reviewer.getId());
        verdictService.execute(verdict.getId(), reviewer.getId());
        return new CaseRecord(scene.dispute().getId(), verdict.getId(), scene.buyer(), scene.seller());
    }

    private Scene openCase(String title, String price, ReasonCode reason, DamageLevel damage) {
        User buyer = register("st_buyer");
        User seller = register("st_seller");
        walletService.recharge(buyer.getId(), new BigDecimal(price).add(new BigDecimal("100.00")));
        PublishReq request = new PublishReq();
        request.setTitle(title);
        request.setDescription("统计用例");
        request.setPrice(new BigDecimal(price));
        request.setCategory("跑腿");
        request.setDeadline(LocalDateTime.now().plusDays(1));
        TradePost post = postService.publish(buyer.getId(), request);
        TradeOrder pending = orderRepository.findByPostIdAndStatusNot(post.getId(), OrderStatus.CANCELLED)
                .orElseThrow();
        TradeOrder order = orderService.accept(pending.getId(), seller.getId());
        DisputeCase dispute = caseService.open(order.getId(), buyer.getId(),
                new OpenDisputeReq(CaseType.APPEAL, reason, damage, "统计用例"));
        return new Scene(order.getId(), buyer, seller, dispute);
    }

    private record Scene(Long orderId, User buyer, User seller, DisputeCase dispute) {
    }

    private Scene openCase(String title, String price) {
        User buyer = register("tl_buyer");
        User seller = register("tl_seller");
        walletService.recharge(buyer.getId(), new BigDecimal(price).add(new BigDecimal("100.00")));
        PublishReq request = new PublishReq();
        request.setTitle(title);
        request.setDescription("时间线用例");
        request.setPrice(new BigDecimal(price));
        request.setCategory("跑腿");
        request.setDeadline(LocalDateTime.now().plusDays(1));
        TradePost post = postService.publish(buyer.getId(), request);
        TradeOrder pending = orderRepository.findByPostIdAndStatusNot(post.getId(), OrderStatus.CANCELLED)
                .orElseThrow();
        TradeOrder order = orderService.accept(pending.getId(), seller.getId());
        DisputeCase dispute = caseService.open(order.getId(), buyer.getId(),
                new OpenDisputeReq(CaseType.APPEAL, ReasonCode.QUALITY, DamageLevel.MAJOR, "质量问题"));
        return new Scene(order.getId(), buyer, seller, dispute);
    }

    private User register(String prefix) {
        return userService.register(prefix + "_" + System.nanoTime(), "123456", "123456", "读模型测试");
    }

    private User admin() {
        return userRepository.findByUsername("admin").orElseThrow();
    }

    private User secondAdmin(String prefix) {
        User user = register(prefix);
        jdbc.sql("update t_user set role = 'ADMIN' where id = :id").param("id", user.getId()).update();
        return user;
    }
}

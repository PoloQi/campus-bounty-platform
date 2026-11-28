package com.campus.bounty.credit;

import com.campus.bounty.credit.dto.HonorRowView;
import com.campus.bounty.credit.dto.JurorLevel;
import com.campus.bounty.dispute.CaseType;
import com.campus.bounty.dispute.DamageLevel;
import com.campus.bounty.dispute.DisputeCase;
import com.campus.bounty.dispute.DisputeCaseService;
import com.campus.bounty.dispute.JuryService;
import com.campus.bounty.dispute.PartyRole;
import com.campus.bounty.dispute.ReasonCode;
import com.campus.bounty.dispute.dto.OpenDisputeReq;
import com.campus.bounty.trade.OrderStatus;
import com.campus.bounty.trade.TradeOrder;
import com.campus.bounty.trade.TradeOrderRepository;
import com.campus.bounty.trade.TradeOrderService;
import com.campus.bounty.trade.TradePostService;
import com.campus.bounty.trade.dto.PublishReq;
import com.campus.bounty.user.User;
import com.campus.bounty.user.UserService;
import com.campus.bounty.wallet.WalletService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.lang.reflect.RecordComponent;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureTestRestTemplate
@ActiveProfiles("test")
class HonorBoardTest {
    private static final AtomicLong SEQUENCE = new AtomicLong();

    @Autowired
    HonorBoardService honorBoardService;
    @Autowired
    JuryService juryService;
    @Autowired
    DisputeCaseService caseService;
    @Autowired
    TradePostService postService;
    @Autowired
    TradeOrderService orderService;
    @Autowired
    TradeOrderRepository orderRepository;
    @Autowired
    CreditEventRepository creditEventRepository;
    @Autowired
    UserCreditRepository userCreditRepository;
    @Autowired
    UserService userService;
    @Autowired
    WalletService walletService;
    @Autowired
    JdbcTemplate jdbcTemplate;

    @Test
    void concluded_case_records_exactly_one_fact_per_juror_with_zero_delta() {
        User seller = juror("honor_seller");
        User buyer = juror("honor_buyer");
        DisputeCase dispute = caseService.open(inProgressOrder(buyer, seller).getId(), buyer.getId(),
                new OpenDisputeReq(CaseType.APPEAL, ReasonCode.QUALITY, DamageLevel.MAJOR, "答案质量不合格"));
        juryService.openVoting(dispute.getId());
        List<User> jurors = List.of(juror("honor_j1"), juror("honor_j2"), juror("honor_j3"));

        jurors.forEach(item -> juryService.vote(dispute.getId(), item.getId(), PartyRole.BUYER, "交付物与约定不符"));

        for (User juror : jurors) {
            List<CreditEvent> facts = creditEventRepository
                    .findByUserIdOrderByIdDesc(juror.getId(), PageRequest.of(0, 20)).getContent().stream()
                    .filter(event -> CreditEvent.TRACK_JURY.equals(event.getTrack())).toList();
            assertEquals(1, facts.size(), "同人同案只应留一条评审事实");
            assertEquals(0, facts.get(0).getDelta().signum(),
                    "S4 已用现金奖励评审，再叠分数就是双重计价，所以事件增量必须为 0");
        }
    }

    @Test
    void jury_facts_never_change_fulfil_points() {
        User seller = juror("honor2_seller");
        User buyer = juror("honor2_buyer");
        DisputeCase dispute = caseService.open(inProgressOrder(buyer, seller).getId(), buyer.getId(),
                new OpenDisputeReq(CaseType.APPEAL, ReasonCode.QUALITY, DamageLevel.MINOR, "小瑕疵"));
        juryService.openVoting(dispute.getId());
        User juror = juror("honor2_j1");
        BigDecimal before = userCreditRepository.findByUserId(juror.getId()).orElseThrow().getFulfilPoints();

        juryService.vote(dispute.getId(), juror.getId(), PartyRole.BUYER, "确实不符合约定");

        assertEquals(0, userCreditRepository.findByUserId(juror.getId()).orElseThrow().getFulfilPoints()
                .compareTo(before), "参与评审不改履约分");
    }

    @Test
    void below_five_effective_reviews_is_not_ranked() {
        // 只跑一案，有效评审数远低于最小样本 5
        User seller = juror("honor3_seller");
        User buyer = juror("honor3_buyer");
        DisputeCase dispute = caseService.open(inProgressOrder(buyer, seller).getId(), buyer.getId(),
                new OpenDisputeReq(CaseType.APPEAL, ReasonCode.LATE, DamageLevel.MODERATE, "迟交数小时"));
        juryService.openVoting(dispute.getId());
        juryService.vote(dispute.getId(), juror("honor3_j1").getId(), PartyRole.SELLER, "已按时交付");

        List<HonorRowView> board = honorBoardService.board(YearMonth.now());

        assertTrue(board.stream().allMatch(row -> row.effectiveReviews() >= 5),
                "低样本不得进入排名：" + board);
    }

    @Test
    void level_requires_both_volume_and_agreement() {
        // 票数够但一致率低 → 不能凭刷量升段
        assertEquals(JurorLevel.TRAINEE, JurorLevel.of(25, new BigDecimal("0.40")));
        // 一致率高但样本少 → 也不能升段
        assertEquals(JurorLevel.BRONZE, JurorLevel.of(5, new BigDecimal("0.90")));
        assertEquals(JurorLevel.SILVER, JurorLevel.of(12, new BigDecimal("0.65")));
        assertEquals(JurorLevel.GOLD, JurorLevel.of(25, new BigDecimal("0.75")));
        assertEquals(JurorLevel.TRAINEE, JurorLevel.of(4, new BigDecimal("1.00")));
    }

    @Test
    void honor_rows_carry_no_identifying_field() {
        List<String> fields = Arrays.stream(HonorRowView.class.getRecordComponents())
                .map(RecordComponent::getName).toList();
        for (String forbidden : List.of("jurorId", "userId", "nickname", "college", "username", "caseId")) {
            assertFalse(fields.contains(forbidden), "榜单行不得含身份字段 " + forbidden);
        }
    }

    private User juror(String prefix) {
        User user = userService.register(prefix + SEQUENCE.incrementAndGet(), "123456", "123456", "评审用户");
        LocalDateTime now = LocalDateTime.now();
        for (int index = 0; index < 3; index++) {
            jdbcTemplate.update("""
                    insert into trade_order (post_id, buyer_id, seller_id, amount, status,
                                            cancel_penalty, refunded_amount, created_at, updated_at)
                    values (?, ?, ?, 1.00, 'COMPLETED', 0.00, 0.00, ?, ?)
                    """, -1L, user.getId(), user.getId(), now, now);
        }
        return user;
    }

    private TradeOrder inProgressOrder(User buyer, User seller) {
        walletService.recharge(buyer.getId(), new BigDecimal("1000.00"));
        PublishReq request = new PublishReq();
        request.setTitle("评审成长用例");
        request.setDescription("S6 匿名表彰榜用例");
        request.setPrice(new BigDecimal("5.00"));
        request.setCategory("跑腿");
        request.setDeadline(LocalDateTime.now().plusDays(1));
        var post = postService.publish(buyer.getId(), request);
        TradeOrder order = orderRepository.findByPostIdAndStatusNot(post.getId(), OrderStatus.CANCELLED).orElseThrow();
        return orderService.accept(order.getId(), seller.getId());
    }
}

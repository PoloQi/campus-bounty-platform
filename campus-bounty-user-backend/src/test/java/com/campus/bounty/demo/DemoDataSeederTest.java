package com.campus.bounty.demo;

import com.campus.bounty.credit.CreditEvent;
import com.campus.bounty.credit.UserCredit;
import com.campus.bounty.dispute.CaseType;
import com.campus.bounty.dispute.DamageLevel;
import com.campus.bounty.dispute.DisputeCase;
import com.campus.bounty.dispute.DisputeCaseService;
import com.campus.bounty.dispute.JuryService;
import com.campus.bounty.dispute.ReasonCode;
import com.campus.bounty.dispute.dto.OpenDisputeReq;
import com.campus.bounty.trade.OrderStatus;
import com.campus.bounty.trade.TradeOrder;
import com.campus.bounty.trade.TradeOrderRepository;
import com.campus.bounty.user.User;
import com.campus.bounty.user.UserRepository;
import com.campus.bounty.wallet.ReconResult;
import com.campus.bounty.wallet.ReconService;
import com.campus.bounty.wallet.WalletService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 演示数据播种器的验收用例。
 *
 * <p>要点不在于"数据造出来了"，而在于"造出来的数据经得起对账"——
 * 演示数据一旦直接 INSERT，答辩现场跑资金监管页立刻不平，反而更糟。
 * 所以这里同时断言：钱包数字符合预期、日终对账 BALANCED、陪审池抽得出人。
 *
 * <p>与并发用例同理，播种会真实落库，因此本类独占一个内存库（见 {@code spring.datasource.url}），
 * 既不读别人的脏数据，也不把 18 笔演示订单留进别人的候选池。
 */
@SpringBootTest(properties = {
        "app.demo.enabled=true",
        "spring.datasource.url=jdbc:h2:mem:campus_bounty_demo;MODE=MySQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE",
})
@ActiveProfiles("test")
class DemoDataSeederTest {
    @Autowired DemoDataSeeder seeder;
    @Autowired UserRepository userRepository;
    @Autowired WalletService walletService;
    @Autowired ReconService reconService;
    @Autowired TradeOrderRepository orderRepository;
    @Autowired DisputeCaseService caseService;
    @Autowired JuryService juryService;
    @Autowired com.campus.bounty.credit.UserCreditRepository userCreditRepository;
    @Autowired com.campus.bounty.credit.FulfilService fulfilService;
    @Autowired com.campus.bounty.credit.CreditViewService creditViewService;
    @Autowired org.springframework.jdbc.core.JdbcTemplate jdbcTemplate;

    @Test
    void seeded_demo_data_keeps_ledger_balanced_and_fills_jury_pool() {
        // 开关打开后播种器由上下文启动时执行，这里直接验收结果
        User buyer = userRepository.findByUsername("demo_buyer").orElseThrow();
        var wallet = walletService.getOrCreate(buyer.getId());
        // 充值 510：托管 80（两条原始悬赏）+ 5 + 5（小法庭）+ 5（迟延案件），
        // 另有 8 元售后演示订单已完成、钱已放给卖家，
        // S6 的评价演示订单由五个档位账号各自发布并支付，不影响 demo_buyer 的余额；
        // 达人榜演示再冻结 10 元定向邀请，等待 demo_taker1 接单
        assertMoney("397.00", wallet.getBalance());
        assertMoney("105.00", wallet.getFrozen());

        ReconResult recon = reconService.run(LocalDate.now());
        assertEquals("BALANCED", recon.getStatus(),
                "演示数据必须自洽，实际 detail=" + recon.getDetail());
        assertEquals(0, recon.getDiff().signum());
        assertEquals(0, recon.getUserMismatchCount());

        // 演示陪审员凭已完成订单获得资格，开放后能主动看到案件，不再依赖随机抽中
        TradeOrder inProgress = inProgressOrder(buyer.getId());
        DisputeCase dispute = caseService.open(inProgress.getId(), buyer.getId(),
                new OpenDisputeReq(CaseType.APPEAL, ReasonCode.QUALITY, DamageLevel.MAJOR, "演示数据验收"));
        juryService.openVoting(dispute.getId());
        User juror = userRepository.findByUsername("demo_juror1").orElseThrow();
        assertTrue(juryService.openCases(juror.getId()).stream()
                .anyMatch(item -> item.getCaseId().equals(dispute.getId())));
        assertEquals(0, juryService.myTasks(juror.getId()).size());

        // S6 演示要件：五档履约分必须齐，否则「换账号看排序与接单上限」这条演示做不出来
        Map<String, String> expectedTiers = new LinkedHashMap<>(Map.of(
                "demo_trusted", "12.0", "demo_normal", "8.0", "demo_watch", "5.0",
                "demo_tight", "2.0", "demo_blocked", "-1.0"));
        for (Map.Entry<String, String> entry : expectedTiers.entrySet()) {
            User tierUser = userRepository.findByUsername(entry.getKey())
                    .orElseThrow(() -> new AssertionError("演示数据缺少档位账号 " + entry.getKey()));
            UserCredit credit = userCreditRepository.findByUserId(tierUser.getId()).orElseThrow();
            assertMoney(entry.getValue(), credit.getFulfilPoints());
            // 分数必须是「算出来」的：12 + Σ(delta) == 当前分，否则演示库账本不可重建
            BigDecimal ledger = new BigDecimal("12").add(
                    fulfilService.ledgerSum(tierUser.getId(), CreditEvent.TRACK_FULFIL));
            assertMoney(entry.getValue(), ledger);
        }

        // 评价墙要真的出分：卖家至少 4 条计分评价，且分数不等于先验 4.00
        User seller = userRepository.findByUsername("demo_seller").orElseThrow();
        var sellerCredit = creditViewService.view(seller.getId(), seller.getId());
        assertTrue(sellerCredit.isShowScore(),
                "演示账号需满最小样本量才能出分，实际计分评价 " + sellerCredit.getReviewCount() + " 条");
        assertTrue(sellerCredit.getCreditScore().compareTo(new BigDecimal("4.00")) > 0,
                "演示账号要能出分且高于先验 4.00：" + sellerCredit.getCreditScore());

        // 重复播种必须幂等：不会产生第二套 demo_ 账号，也不会二次充值
        seeder.run(null);
        assertEquals(1, userRepository.findAll().stream()
                .filter(user -> "demo_buyer".equals(user.getUsername())).count());
        assertMoney("397.00", walletService.getOrCreate(buyer.getId()).getBalance());
    }

    private TradeOrder inProgressOrder(Long buyerId) {
        List<TradeOrder> orders = orderRepository.findByBuyerIdOrderByIdDesc(buyerId);
        return orders.stream()
                .filter(order -> order.getStatus() == OrderStatus.IN_PROGRESS)
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("演示数据缺少进行中订单"));
    }

    private void assertMoney(String expected, BigDecimal actual) {
        assertEquals(0, new BigDecimal(expected).compareTo(actual),
                "期望 " + expected + "，实际 " + actual);
    }
}

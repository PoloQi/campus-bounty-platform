package com.campus.bounty.trade;

import com.campus.bounty.common.BizException;
import com.campus.bounty.dispute.CaseType;
import com.campus.bounty.dispute.DamageLevel;
import com.campus.bounty.dispute.DisputeCase;
import com.campus.bounty.dispute.DisputeCaseService;
import com.campus.bounty.dispute.ReasonCode;
import com.campus.bounty.dispute.dto.OpenDisputeReq;
import com.campus.bounty.trade.dto.DeliverReq;
import com.campus.bounty.trade.dto.DeliveryVerifyView;
import com.campus.bounty.trade.dto.DeliveryView;
import com.campus.bounty.trade.dto.PublishReq;
import com.campus.bounty.user.User;
import com.campus.bounty.user.UserService;
import com.campus.bounty.wallet.WalletService;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 交付凭证可校验（O-8）。
 *
 * <p>唯一真正要证明的事：**正常凭证判一致，改一个字符判失配**。
 * 其余用例补上「非当事人拿不到」与「历史无摘要不报错」两条边界。
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class DeliveryDigestVerifyTest {
    private static final AtomicLong SEQUENCE = new AtomicLong();

    @Autowired TradePostService postService;
    @Autowired TradeOrderService orderService;
    @Autowired DeliveryService deliveryService;
    @Autowired TradeOrderRepository orderRepository;
    @Autowired DisputeCaseService caseService;
    @Autowired UserService userService;
    @Autowired WalletService walletService;
    @Autowired JdbcTemplate jdbcTemplate;
    @PersistenceContext EntityManager entityManager;

    @Test
    void intact_delivery_verifies_consistent() {
        TradeOrder order = deliveredOrder();

        DeliveryVerifyView result = deliveryService.verify(order.getId());

        assertEquals(DeliveryVerifyView.CONSISTENT, result.status());
        assertTrue(result.matches());
        assertNotNull(result.digestShort());
        assertEquals(result.digestShort(), result.storedDigestShort());
        assertEquals(12, result.digestShort().length(), "只回前 12 位");
    }

    @Test
    void changing_one_character_in_note_breaks_the_digest() {
        TradeOrder order = deliveredOrder();
        String note = jdbcTemplate.queryForObject(
                "select note from t_delivery where order_id = ?", String.class, order.getId());
        jdbcTemplate.update("update t_delivery set note = ? where order_id = ?",
                note + "!", order.getId());
        entityManager.flush();
        entityManager.clear();

        DeliveryVerifyView result = deliveryService.verify(order.getId());

        assertEquals(DeliveryVerifyView.MISMATCH, result.status(), "改一个字符就必须失配");
        assertFalse(result.matches());
        assertFalse(result.digestShort().equals(result.storedDigestShort()));
    }

    @Test
    void non_participant_cannot_read_delivery() {
        TradeOrder order = deliveredOrder();
        User outsider = register("digest_outsider");

        assertThrows(BizException.class, () -> orderService.deliveryView(order.getId(), outsider.getId()));
        // 摘要短值只随视图下发，视图本身受参与方校验保护
        DeliveryView view = orderService.deliveryView(order.getId(), order.getBuyerId());
        assertNotNull(view.getDigestShort());
    }

    @Test
    void legacy_delivery_without_digest_reports_no_digest() {
        TradeOrder order = deliveredOrder();
        jdbcTemplate.update("update t_delivery set digest = null where order_id = ?", order.getId());
        entityManager.flush();
        entityManager.clear();

        DeliveryVerifyView result = deliveryService.verify(order.getId());

        assertEquals(DeliveryVerifyView.NO_DIGEST, result.status());
        assertFalse(result.matches());
        assertNull(result.digestShort(), "没有摘要时不给短值，前端据此显示「无摘要」");
        // 当事人视图同样要能表达「无摘要」而不报错
        assertNull(orderService.deliveryView(order.getId(), order.getBuyerId()).getDigestShort());
    }

    @Test
    void admin_can_verify_from_order_and_dispute_contexts() {
        TradeOrder order = deliveredOrder();
        // 争议详情页拿到的也是订单 id：同一个入口必须能直接用
        DisputeCase dispute = caseService.open(order.getId(), order.getBuyerId(),
                new OpenDisputeReq(CaseType.APPEAL, ReasonCode.QUALITY, DamageLevel.MINOR, "验收凭证"));

        assertEquals(DeliveryVerifyView.CONSISTENT,
                deliveryService.verify(order.getId()).status());
        assertEquals(DeliveryVerifyView.CONSISTENT,
                deliveryService.verify(dispute.getOrderId()).status());
    }

    // ---------------------------------------------------------------- helpers

    private TradeOrder deliveredOrder() {
        User buyer = register("digest_buyer");
        User seller = register("digest_seller");
        walletService.recharge(buyer.getId(), new BigDecimal("200.00"));

        PublishReq request = new PublishReq();
        request.setTitle("凭证校验 " + SEQUENCE.incrementAndGet());
        request.setDescription("凭证校验测试");
        request.setPrice(new BigDecimal("10.00"));
        request.setCategory("跑腿");
        request.setDeadline(LocalDateTime.now().plusDays(1));
        TradePost post = postService.publish(buyer.getId(), request, UUID.randomUUID());
        TradeOrder pending = orderRepository.findByPostIdAndStatusNot(post.getId(), OrderStatus.CANCELLED)
                .orElseThrow();
        TradeOrder accepted = orderService.accept(pending.getId(), seller.getId());
        return orderService.deliver(accepted.getId(), seller.getId(),
                new DeliverReq("已完成，凭证见附图", List.of("/uploads/digest.png")));
    }

    private User register(String prefix) {
        return userService.register(prefix + "_" + SEQUENCE.incrementAndGet(),
                "123456", "123456", "凭证校验测试");
    }
}

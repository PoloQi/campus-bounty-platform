package com.campus.bounty.trade;

import com.campus.bounty.dispute.CaseType;
import com.campus.bounty.dispute.DamageLevel;
import com.campus.bounty.dispute.ImpactScope;
import com.campus.bounty.dispute.ReasonCode;
import com.campus.bounty.dispute.RemedyType;
import com.campus.bounty.dispute.SubReasonCode;
import com.campus.bounty.dispute.dto.OpenDisputeReq;
import com.campus.bounty.trade.dto.EscalateClaimReq;
import com.campus.bounty.trade.dto.RefundClaimReq;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * 请求体反序列化契约。
 *
 * <p>为什么必须单独测：三个 DTO 都为了兼容旧构造点保留了重载构造器，
 * 而 Jackson 面对「多个构造器」可能挑错那个——挑错不会报错，只会把
 * {@code subReasonCode / impactScope / remedyType} 静默丢掉，
 * 然后服务端按旧路径把用户自选的档位当成事实。编译通过说明不了这件事。
 *
 * <p>用 Spring 容器里的那个 mapper（MVC 用的就是它），不是自己 new 一个：
 * 版本与配置不同，自建的 mapper 测不出线上的行为。
 */
@SpringBootTest
@ActiveProfiles("test")
class RefundReasonJsonBindingTest {
    @Autowired ObjectMapper objectMapper;

    @Test
    void structured_refund_body_binds_all_three_fact_fields() {
        String json = """
                {"scope":"ONGOING","reasonCode":"QUALITY","subReasonCode":"NEEDS_REWORK",
                 "impactScope":"PARTIAL_ITEM","remedyType":"PARTIAL_REFUND","amount":20.00,
                 "reason":"交付的笔记缺了后三章"}""";

        RefundClaimReq request = objectMapper.readValue(json, RefundClaimReq.class);

        assertEquals(ReasonCode.QUALITY, request.reasonCode());
        assertEquals(SubReasonCode.NEEDS_REWORK, request.subReasonCode());
        assertEquals(ImpactScope.PARTIAL_ITEM, request.impactScope());
        assertEquals(RemedyType.PARTIAL_REFUND, request.remedyType());
        assertEquals(RefundClaimScope.ONGOING, request.scope());
        assertNull(request.damageLevel(), "新客户端不再提交损害程度");
    }

    @Test
    void legacy_refund_body_still_binds_without_the_new_fields() {
        String json = """
                {"scope":"ONGOING","reasonCode":"QUALITY","damageLevel":"MAJOR","amount":20.00,
                 "reason":"交付的笔记缺了后三章"}""";

        RefundClaimReq request = objectMapper.readValue(json, RefundClaimReq.class);

        assertEquals(DamageLevel.MAJOR, request.damageLevel());
        assertNull(request.subReasonCode());
        assertNull(request.impactScope());
        assertNull(request.remedyType());
    }

    @Test
    void dispute_body_binds_the_facts_and_old_body_still_works() {
        String structured = """
                {"caseType":"APPEAL","reasonCode":"MISMATCH","subReasonCode":"CORE_DIFF",
                 "impactScope":"PARTIAL_ITEM","reason":"核心章节完全对不上"}""";
        OpenDisputeReq newStyle = objectMapper.readValue(structured, OpenDisputeReq.class);
        assertEquals(SubReasonCode.CORE_DIFF, newStyle.subReasonCode());
        assertEquals(ImpactScope.PARTIAL_ITEM, newStyle.impactScope());
        assertEquals(CaseType.APPEAL, newStyle.caseType());

        String legacy = """
                {"caseType":"APPEAL","reasonCode":"MISMATCH","damageLevel":"MAJOR","reason":"核心章节完全对不上"}""";
        OpenDisputeReq oldStyle = objectMapper.readValue(legacy, OpenDisputeReq.class);
        assertEquals(DamageLevel.MAJOR, oldStyle.damageLevel());
        assertNull(oldStyle.subReasonCode());
    }

    @Test
    void escalate_body_binds_the_facts() {
        String json = """
                {"reasonCode":"LATE","subReasonCode":"LATE_GT_6H","impactScope":"PARTIAL_TIME",
                 "remedyType":"PARTIAL_REFUND"}""";

        EscalateClaimReq request = objectMapper.readValue(json, EscalateClaimReq.class);

        assertEquals(ReasonCode.LATE, request.reasonCode());
        assertEquals(SubReasonCode.LATE_GT_6H, request.subReasonCode());
        assertEquals(ImpactScope.PARTIAL_TIME, request.impactScope());
        assertEquals(RemedyType.PARTIAL_REFUND, request.remedyType());
    }
}

package com.campus.bounty.dispute;

import java.util.List;

/**
 * 诉求：用户希望怎么解决。
 *
 * <p>它<b>不</b>参与判责规则表的查表 key——「我想全额退」不等于「对方全责」，
 * 责任仍由小法庭/管理员按证据认定。它只决定协商单的金额口径和后续的协商形态。
 *
 * <p>Phase 1 只开放两种金钱诉求。{@link #REDO} / {@link #COMPENSATE} 是给 Phase 3 预留的：
 * 补做与补偿要各自的状态机（延长 dueAt、分账记账），现在写进去只会造出一堆没人处理的分支。
 *
 * <p>刻意不做 {@code CANCEL}：进行中的全额退款本来就会把订单置为 CANCELLED
 * （见 {@code closeByRefundAgreement}），再列一个「取消」只会让用户分不清
 * 「取消订单」和「退款」。前端把 FULL_REFUND 的文案写成「全额退款（订单将取消）」即可。
 */
public enum RemedyType {
    /** 全额退款；进行中订单会被取消 */
    FULL_REFUND,
    /** 部分退款，金额在可退上限内协商 */
    PARTIAL_REFUND,
    /** 补做 / 重做（Phase 3） */
    REDO,
    /** 退款之外另计补偿（Phase 3） */
    COMPENSATE;

    /** Phase 1 可选的诉求 */
    public static List<RemedyType> phaseOneSelectable() {
        return List.of(FULL_REFUND, PARTIAL_REFUND);
    }
}

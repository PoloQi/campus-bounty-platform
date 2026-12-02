package com.campus.bounty.trade;

import com.campus.bounty.common.ApiResponse;
import com.campus.bounty.config.CurrentUser;
import com.campus.bounty.dispute.DisputeCase;
import com.campus.bounty.trade.dto.EscalateClaimReq;
import com.campus.bounty.trade.dto.RefundClaimReq;
import com.campus.bounty.trade.dto.RefundClaimReplyReq;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 退款 / 售后协商入口。
 *
 * <p>路径刻意放在 {@code /orders/{id}/refund-claims} 下：协商是订单的一部分，
 * 从订单进得去、也只在订单里有意义，不做成独立的「我的退款单」页面。
 */
@RestController
@RequestMapping("/api/trade")
@RequiredArgsConstructor
public class RefundClaimController {
    private final RefundClaimService claimService;

    /** 买家申请退款（进行中/待确认）或售后（已完成 7 天内） */
    @PostMapping("/orders/{orderId}/refund-claims")
    public ApiResponse<RefundClaim> open(@PathVariable Long orderId,
                                         @Valid @RequestBody RefundClaimReq request) {
        return ApiResponse.ok(claimService.create(orderId, CurrentUser.id(), request));
    }

    @GetMapping("/orders/{orderId}/refund-claims")
    public ApiResponse<List<RefundClaim>> byOrder(@PathVariable Long orderId) {
        return ApiResponse.ok(claimService.listByOrder(orderId, CurrentUser.id()));
    }

    /** 接单者同意退款：当场退款，订单了结 */
    @PostMapping("/refund-claims/{id}/agree")
    public ApiResponse<RefundClaim> agree(@PathVariable Long id,
                                          @RequestBody(required = false) RefundClaimReplyReq request) {
        return ApiResponse.ok(claimService.agree(id, CurrentUser.id(), request == null ? null : request.reply()));
    }

    /** 接单者拒绝：必须写理由，买家据此决定要不要申请平台介入 */
    @PostMapping("/refund-claims/{id}/reject")
    public ApiResponse<RefundClaim> reject(@PathVariable Long id,
                                           @RequestBody(required = false) RefundClaimReplyReq request) {
        return ApiResponse.ok(claimService.reject(id, CurrentUser.id(), request == null ? null : request.reply()));
    }

    @PostMapping("/refund-claims/{id}/withdraw")
    public ApiResponse<RefundClaim> withdraw(@PathVariable Long id) {
        return ApiResponse.ok(claimService.withdraw(id, CurrentUser.id()));
    }

    /** 协商不成 → 申请平台介入，返回新建的争议案件 */
    @PostMapping("/refund-claims/{id}/escalate")
    public ApiResponse<DisputeCase> escalate(@PathVariable Long id,
                                             @RequestBody(required = false) EscalateClaimReq request) {
        return ApiResponse.ok(claimService.escalate(id, CurrentUser.id(), request));
    }

    @GetMapping("/refund-claims/mine")
    public ApiResponse<List<RefundClaim>> mine() {
        return ApiResponse.ok(claimService.listMine(CurrentUser.id()));
    }
}

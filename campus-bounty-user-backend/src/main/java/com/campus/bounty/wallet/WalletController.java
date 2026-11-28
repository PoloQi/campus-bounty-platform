package com.campus.bounty.wallet;

import com.campus.bounty.common.ApiResponse;
import com.campus.bounty.config.CurrentUser;
import com.campus.bounty.wallet.dto.RechargeOrderView;
import com.campus.bounty.wallet.dto.RechargeReq;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/wallet")
@RequiredArgsConstructor
public class WalletController {
    private final WalletService walletService;
    private final PaymentService paymentService;

    @GetMapping
    public ApiResponse<Wallet> mine() {
        return ApiResponse.ok(walletService.getOrCreate(CurrentUser.id()));
    }

    /**
     * 一键充值（兼容既有前端）。底层仍走支付单，余额可反查单据。
     * 带 Idempotency-Key 时，重复提交不会重复入账。
     */
    @PostMapping("/recharge")
    public ApiResponse<Wallet> recharge(@Valid @RequestBody RechargeReq request,
            @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey) {
        return ApiResponse.ok(paymentService.rechargeNow(CurrentUser.id(), request.getAmount(), idempotencyKey));
    }

    /**
     * 两段式充值第一步：只建单，不动余额。用于演示"回调前余额不变"。
     */
    @PostMapping("/recharge/orders")
    public ApiResponse<RechargeOrderView> createRechargeOrder(@Valid @RequestBody RechargeReq request,
            @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey) {
        return ApiResponse.ok(RechargeOrderView.of(
                paymentService.createRecharge(CurrentUser.id(), request.getAmount(), idempotencyKey)));
    }

    /**
     * 两段式充值第二步：模拟网关回调。重复调用返回同一张已支付单，余额只加一次。
     */
    @PostMapping("/recharge/orders/{orderNo}/mock-pay")
    public ApiResponse<RechargeOrderView> mockPay(@PathVariable String orderNo) {
        Long userId = CurrentUser.id();
        PaymentOrder order = paymentService.view(userId, orderNo);
        return ApiResponse.ok(RechargeOrderView.of(
                paymentService.callback(orderNo, "MOCK-" + orderNo, order.getAmount())));
    }

    @GetMapping("/recharge/orders")
    public ApiResponse<List<RechargeOrderView>> myRechargeOrders() {
        return ApiResponse.ok(paymentService.listMine(CurrentUser.id()).stream()
                .map(RechargeOrderView::of)
                .toList());
    }

    @GetMapping("/recharge/orders/{orderNo}")
    public ApiResponse<RechargeOrderView> rechargeOrder(@PathVariable String orderNo) {
        return ApiResponse.ok(RechargeOrderView.of(paymentService.view(CurrentUser.id(), orderNo)));
    }

    @GetMapping("/logs")
    public ApiResponse<List<WalletLog>> logs() {
        return ApiResponse.ok(walletService.logs(CurrentUser.id()));
    }
}

package com.campus.bounty.admin;

import com.campus.bounty.common.ApiResponse;
import com.campus.bounty.config.CurrentUser;
import com.campus.bounty.trade.DeliveryService;
import com.campus.bounty.trade.dto.DeliveryVerifyView;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 交付凭证校验。只读重算，不改任何数据。
 *
 * <p>做成 POST 而不是 GET：它是「现在跑一次比对」这个动作，
 * 每次结果都带 {@code checkedAt}，缓存住它反而会误导「刚查过没问题」。
 */
@RestController
@RequestMapping("/api/admin")
@RequiredArgsConstructor
public class AdminDeliveryController {
    private final DeliveryService deliveryService;
    private final AdminService adminService;

    @PostMapping("/orders/{id}/delivery/verify")
    public ApiResponse<DeliveryVerifyView> verify(@PathVariable Long id) {
        adminService.requireStaff(CurrentUser.id());
        return ApiResponse.ok(deliveryService.verify(id));
    }
}

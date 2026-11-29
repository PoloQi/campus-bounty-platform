package com.campus.bounty.subscription;

import com.campus.bounty.common.ApiResponse;
import com.campus.bounty.config.CurrentUser;
import com.campus.bounty.subscription.dto.SubscriptionView;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.util.List;

/** 新单订阅的增删改查。全部需登录，且只能操作自己的订阅。 */
@RestController
@RequestMapping("/api/subscriptions")
@RequiredArgsConstructor
public class SubscriptionController {
    private final SubscriptionService subscriptionService;

    @GetMapping
    public ApiResponse<List<SubscriptionView>> mine() {
        return ApiResponse.ok(subscriptionService.mine(CurrentUser.id()));
    }

    @PostMapping
    public ApiResponse<SubscriptionView> create(@RequestBody CreateSubscriptionReq request) {
        return ApiResponse.ok(subscriptionService.create(CurrentUser.id(),
                request == null ? null : request.keyword(),
                request == null ? null : request.category(),
                request == null ? null : request.minAmount()));
    }

    @PatchMapping("/{id}")
    public ApiResponse<SubscriptionView> update(@PathVariable Long id,
                                                @RequestBody UpdateSubscriptionReq request) {
        return ApiResponse.ok(subscriptionService.setEnabled(CurrentUser.id(), id,
                request != null && Boolean.TRUE.equals(request.enabled())));
    }

    @DeleteMapping("/{id}")
    public ApiResponse<Void> delete(@PathVariable Long id) {
        subscriptionService.delete(CurrentUser.id(), id);
        return ApiResponse.ok();
    }

    record CreateSubscriptionReq(String keyword, String category, BigDecimal minAmount) {
    }

    record UpdateSubscriptionReq(Boolean enabled) {
    }
}

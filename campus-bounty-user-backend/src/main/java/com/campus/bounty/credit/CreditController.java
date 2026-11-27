package com.campus.bounty.credit;

import com.campus.bounty.common.ApiResponse;
import com.campus.bounty.config.CurrentUser;
import com.campus.bounty.credit.dto.UserCreditView;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 信用主页接口。
 *
 * <p>需要登录（SecurityConfig 默认策略），不开放匿名：平台只在校内使用，
 * 匿名抓分接口只会招来刷分，而且会把「谁评价了谁」这件事公开出去。
 */
@RestController
@RequestMapping("/api/users")
@RequiredArgsConstructor
public class CreditController {
    private final CreditViewService creditViewService;

    @GetMapping("/{userId}/credit")
    public ApiResponse<UserCreditView> credit(@PathVariable Long userId) {
        return ApiResponse.ok(creditViewService.view(userId, CurrentUser.id()));
    }
}

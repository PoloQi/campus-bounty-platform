package com.campus.bounty.provider;

import com.campus.bounty.common.ApiResponse;
import com.campus.bounty.config.CurrentUser;
import com.campus.bounty.provider.dto.ProviderAdminView;
import com.campus.bounty.provider.dto.ProviderReviewReq;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理端服务者审核。
 *
 * <p>四个动作分成四个端点而不是一个 {@code /review} 带 action 参数：
 * 每个动作的前置条件不同（只有待审能驳回、只有已通过能暂停），
 * 拆开之后「状态不对时该用哪个按钮」由接口本身回答，前端不必再维护一份动作矩阵。
 */
@RestController
@RequestMapping("/api/admin/service-providers")
@RequiredArgsConstructor
public class AdminServiceProviderController {
    private final ServiceProviderService providerService;

    @GetMapping
    public ApiResponse<ProviderAdminView.Page> list(
            @RequestParam(required = false) ServiceProviderStatus status,
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "0") int page) {
        return ApiResponse.ok(providerService.page(status, keyword, page));
    }

    @GetMapping("/{id}")
    public ApiResponse<ProviderAdminView> detail(@PathVariable Long id) {
        return ApiResponse.ok(providerService.detail(id));
    }

    @PostMapping("/{id}/approve")
    public ApiResponse<ProviderAdminView> approve(@PathVariable Long id,
            @RequestBody(required = false) ProviderReviewReq request) {
        return ApiResponse.ok(providerService.approve(CurrentUser.id(), id,
                request == null ? null : request.getComment()));
    }

    @PostMapping("/{id}/reject")
    public ApiResponse<ProviderAdminView> reject(@PathVariable Long id,
            @RequestBody(required = false) ProviderReviewReq request) {
        return ApiResponse.ok(providerService.reject(CurrentUser.id(), id,
                request == null ? null : request.getComment()));
    }

    @PostMapping("/{id}/suspend")
    public ApiResponse<ProviderAdminView> suspend(@PathVariable Long id,
            @RequestBody(required = false) ProviderReviewReq request) {
        return ApiResponse.ok(providerService.suspend(CurrentUser.id(), id,
                request == null ? null : request.getComment()));
    }

    @PostMapping("/{id}/reinstate")
    public ApiResponse<ProviderAdminView> reinstate(@PathVariable Long id,
            @RequestBody(required = false) ProviderReviewReq request) {
        return ApiResponse.ok(providerService.reinstate(CurrentUser.id(), id,
                request == null ? null : request.getComment()));
    }
}

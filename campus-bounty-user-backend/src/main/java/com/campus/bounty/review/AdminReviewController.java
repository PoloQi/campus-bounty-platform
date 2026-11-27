package com.campus.bounty.review;

import com.campus.bounty.admin.AdminService;
import com.campus.bounty.common.ApiResponse;
import com.campus.bounty.config.CurrentUser;
import com.campus.bounty.review.dto.ReviewHandleReq;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理端评价治理。
 *
 * <p>/api/admin/** 已由 SecurityConfig 卡住 ADMIN 角色，这里仍逐个调 {@code requireAdmin}：
 * 与既有管理端控制器（AdminCaseController）保持同一写法，避免以后有人把这条路径
 * 从安全配置里挪出去时，接口就静默变成任意登录用户可调用。
 */
@RestController
@RequestMapping("/api/admin/reviews")
@RequiredArgsConstructor
public class AdminReviewController {
    private final AdminService adminService;
    private final ReviewAppealService appealService;

    @GetMapping("/pending")
    public ApiResponse<Page<ReviewAppeal>> pending(@RequestParam(defaultValue = "0") int page) {
        adminService.requireAdmin(CurrentUser.id());
        return ApiResponse.ok(appealService.pending(page));
    }

    @PostMapping("/{appealId}/handle")
    public ApiResponse<Long> handle(@PathVariable Long appealId, @RequestBody ReviewHandleReq request) {
        Long adminId = CurrentUser.id();
        adminService.requireAdmin(adminId);
        return ApiResponse.ok(appealService.handle(appealId, request, adminId).getId());
    }
}

package com.campus.bounty.review;

import com.campus.bounty.admin.AdminService;
import com.campus.bounty.common.ApiResponse;
import com.campus.bounty.config.CurrentUser;
import com.campus.bounty.review.dto.AdminReviewRow;
import com.campus.bounty.review.dto.ReviewHandleReq;
import com.campus.bounty.review.dto.ReviewStatsView;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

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
    private final ReviewRepository reviewRepository;
    private final ReviewStatsService statsService;

    /**
     * 待人工审核的评价。与待处理申诉是两个端点而不是合成一个：
     * 两类对象的字段集几乎不重叠，硬并成一个 DTO 只会让治理台出现一整列空白。
     */
    @GetMapping("/risky")
    public ApiResponse<List<AdminReviewRow>> risky() {
        adminService.requireAdmin(CurrentUser.id());
        return ApiResponse.ok(reviewRepository.findByStatusOrderByIdDesc(ReviewStatus.PENDING).stream()
                .map(AdminReviewRow::of).toList());
    }

    @GetMapping("/stats")
    public ApiResponse<ReviewStatsView> stats() {
        adminService.requireAdmin(CurrentUser.id());
        return ApiResponse.ok(statsService.stats());
    }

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

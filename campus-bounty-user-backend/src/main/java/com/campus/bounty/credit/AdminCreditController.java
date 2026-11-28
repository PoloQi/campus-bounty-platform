package com.campus.bounty.credit;

import com.campus.bounty.admin.AdminService;
import com.campus.bounty.common.ApiResponse;
import com.campus.bounty.common.BizException;
import com.campus.bounty.config.CurrentUser;
import com.campus.bounty.credit.dto.CreditEventRow;
import com.campus.bounty.credit.dto.CreditGrantReq;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 管理端信用中心。
 *
 * <p>{@code /grant} 的请求体<b>刻意没有任何金额字段</b>：履约分的后果只有接单上限、
 * 发布额度、曝光与陪审资格。接口一旦能传钱，它就成了平台对学生的罚款权（或奖励权），
 * 那是合规红线，不是「以后可配置」的问题。
 */
@RestController
@RequestMapping("/api/admin/credit")
@RequiredArgsConstructor
public class AdminCreditController {
    /** 同步重算必须封顶：不传 userIds 时最多跑这么多人，否则一次点击等于全表扫描 */
    private static final int RECALC_HARD_LIMIT = 500;
    private static final int PAGE = 50;

    private final AdminService adminService;
    private final CreditAdminService creditAdminService;
    private final CreditRecalcService recalcService;
    private final UserCreditRepository userCreditRepository;
    private final CreditEventRepository creditEventRepository;

    public record RecalcResult(int scanned, int changed, long elapsedMs) {
    }

    public record RecalcRequest(List<Long> userIds) {
    }

    @PostMapping("/recalc")
    public ApiResponse<RecalcResult> recalc(@RequestBody(required = false) RecalcRequest request) {
        Long adminId = CurrentUser.id();
        adminService.requireAdmin(adminId);
        List<Long> specified = request == null || request.userIds() == null
                ? List.of() : request.userIds();
        if (specified.size() > 200) {
            throw new BizException("一次最多指定 200 个用户");
        }

        List<Long> users = specified.isEmpty()
                ? userCreditRepository.findReviewedUserIds(PageRequest.of(0, RECALC_HARD_LIMIT))
                : specified;

        long started = System.currentTimeMillis();
        int changed = 0;
        // 每页一个短事务。整轮包在一个事务里会独占 2 个连接中的 1 个，前台直接超时
        for (int from = 0; from < users.size(); from += PAGE) {
            changed += recalcService.recalcPage(users.subList(from, Math.min(from + PAGE, users.size())));
        }
        long elapsed = System.currentTimeMillis() - started;
        creditAdminService.auditRecalc(adminId, users.size(), changed, elapsed);
        return ApiResponse.ok(new RecalcResult(users.size(), changed, elapsed));
    }

    @GetMapping("/users/{userId}/events")
    public ApiResponse<List<CreditEventRow>> events(@PathVariable Long userId) {
        adminService.requireAdmin(CurrentUser.id());
        return ApiResponse.ok(creditEventRepository
                .findByUserIdOrderByIdDesc(userId, PageRequest.of(0, 100)).getContent()
                .stream().map(CreditEventRow::of).toList());
    }

    @PostMapping("/{userId}/grant")
    public ApiResponse<Long> grant(@PathVariable Long userId, @RequestBody CreditGrantReq request) {
        Long adminId = CurrentUser.id();
        adminService.requireAdmin(adminId);
        return ApiResponse.ok(creditAdminService.grantTrainingBonus(userId, request.getNote(), adminId));
    }
}

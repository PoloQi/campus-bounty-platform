package com.campus.bounty.dispute;

import com.campus.bounty.admin.AdminService;
import com.campus.bounty.common.ApiResponse;
import com.campus.bounty.config.CurrentUser;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 管理端处罚与追偿。追偿是唯一的"主动扣款"入口，因此每个动作都写审计。
 */
@RestController
@RequestMapping("/api/admin")
@RequiredArgsConstructor
public class PenaltyController {
    private final AdminService adminService;
    private final PenaltyService penaltyService;

    public record PenaltyPage(List<Penalty> items, int page, boolean hasNext) {
    }

    @GetMapping("/penalties")
    public ApiResponse<PenaltyPage> list(@RequestParam(required = false) String status,
                                         @RequestParam(required = false) String type,
                                         @RequestParam(defaultValue = "0") int page) {
        adminService.requireStaff(CurrentUser.id());
        Page<Penalty> result = penaltyService.page(status, type, page);
        return ApiResponse.ok(new PenaltyPage(result.getContent(), result.getNumber(), result.hasNext()));
    }

    @PostMapping("/penalties/{id}/recover")
    public ApiResponse<Penalty> recover(@PathVariable Long id) {
        Long adminId = CurrentUser.id();
        adminService.requireStaff(adminId);
        return ApiResponse.ok(penaltyService.recover(id, adminId));
    }
}

package com.campus.bounty.wallet;

import com.campus.bounty.common.ApiResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.List;

/**
 * 对账管理端入口。手动触发是为了验收演示：
 * 改错一个余额 → 点一次"立即对账" → 差异立刻出现，不必等到次日凌晨。
 */
@RestController
@RequestMapping("/api/admin/recon")
@RequiredArgsConstructor
public class ReconController {
    private final ReconService reconService;

    @PostMapping("/run")
    public ApiResponse<ReconResult> run(
            @RequestParam(required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {
        return ApiResponse.ok(reconService.run(date == null ? LocalDate.now() : date));
    }

    @GetMapping("/latest")
    public ApiResponse<ReconResult> latest() {
        return ApiResponse.ok(reconService.latest());
    }

    @GetMapping("/history")
    public ApiResponse<List<ReconResult>> history() {
        return ApiResponse.ok(reconService.history());
    }
}

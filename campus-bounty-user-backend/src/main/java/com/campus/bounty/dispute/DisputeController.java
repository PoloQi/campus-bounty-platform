package com.campus.bounty.dispute;

import com.campus.bounty.common.ApiResponse;
import com.campus.bounty.config.CurrentUser;
import com.campus.bounty.dispute.dto.CaseView;
import com.campus.bounty.dispute.dto.EvidenceReq;
import com.campus.bounty.dispute.dto.OpenDisputeReq;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 争议入口。与旧的 /appeal 并存一个 Sprint：旧接口保证前端不炸，
 * 新接口承载举证、答辩、脱敏视图这些旧模型装不下的东西。
 */
@RestController
@RequestMapping("/api/trade")
@RequiredArgsConstructor
public class DisputeController {
    private final DisputeCaseService caseService;
    private final VerdictAppealService verdictAppealService;

    @PostMapping("/orders/{orderId}/dispute")
    public ApiResponse<DisputeCase> open(@PathVariable Long orderId,
            @Valid @RequestBody OpenDisputeReq request) {
        return ApiResponse.ok(caseService.open(orderId, CurrentUser.id(), request));
    }

    @GetMapping("/orders/{orderId}/cases")
    public ApiResponse<List<DisputeCase>> byOrder(@PathVariable Long orderId) {
        return ApiResponse.ok(caseService.listByOrder(orderId, CurrentUser.id()));
    }

    @GetMapping("/cases/mine")
    public ApiResponse<List<DisputeCase>> mine() {
        return ApiResponse.ok(caseService.listMine(CurrentUser.id()));
    }

    @GetMapping("/cases/{id}")
    public ApiResponse<CaseView> view(@PathVariable Long id) {
        return ApiResponse.ok(caseService.view(id, CurrentUser.id()));
    }

    @PostMapping("/cases/{id}/evidence")
    public ApiResponse<CaseEvidence> evidence(@PathVariable Long id, @RequestBody EvidenceReq request) {
        return ApiResponse.ok(caseService.submitEvidence(id, CurrentUser.id(), request));
    }

    @PostMapping("/cases/{id}/withdraw")
    public ApiResponse<DisputeCase> withdraw(@PathVariable Long id) {
        return ApiResponse.ok(caseService.withdraw(id, CurrentUser.id()));
    }

    /** 复核申请：裁决执行后 7 天内，每方每案一次 */
    public record VerdictAppealReq(String reason, String evidence) {
    }

    @PostMapping("/verdicts/{id}/appeal")
    public ApiResponse<VerdictAppeal> appealVerdict(@PathVariable Long id,
                                                    @RequestBody VerdictAppealReq request) {
        return ApiResponse.ok(verdictAppealService.apply(id, CurrentUser.id(),
                request.reason(), request.evidence()));
    }

    @GetMapping("/verdicts/{id}/appeals")
    public ApiResponse<List<VerdictAppeal>> myVerdictAppeals(@PathVariable Long id) {
        return ApiResponse.ok(verdictAppealService.listByVerdict(id, CurrentUser.id()));
    }

    /** 否决权：每方一次，无理由更换裁判者 */
    @PostMapping("/cases/{id}/challenge")
    public ApiResponse<DisputeCase> challenge(@PathVariable Long id) {
        return ApiResponse.ok(caseService.challenge(id, CurrentUser.id()));
    }
}

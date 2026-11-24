package com.campus.bounty.dispute;

import com.campus.bounty.common.ApiResponse;
import com.campus.bounty.common.BizException;
import com.campus.bounty.config.CurrentUser;
import com.campus.bounty.dispute.dto.JuryCaseView;
import com.campus.bounty.dispute.dto.JuryEligibilityView;
import com.campus.bounty.dispute.dto.JuryPublicCaseView;
import com.campus.bounty.dispute.dto.JuryReviewView;
import com.campus.bounty.dispute.dto.JuryTaskView;
import com.campus.bounty.dispute.dto.JuryVoteResult;
import com.campus.bounty.dispute.dto.VoteReq;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/jury")
@RequiredArgsConstructor
public class JuryController {
    private final JuryService juryService;

    @GetMapping("/eligibility")
    public ApiResponse<JuryEligibilityView> eligibility() {
        return ApiResponse.ok(juryService.eligibility(CurrentUser.id()));
    }

    @GetMapping("/cases/open")
    public ApiResponse<List<JuryCaseView>> openCases() {
        return ApiResponse.ok(juryService.openCases(CurrentUser.id()));
    }

    @GetMapping("/cases/mine")
    public ApiResponse<List<JuryReviewView>> myReviews() {
        return ApiResponse.ok(juryService.myReviews(CurrentUser.id()));
    }

    @GetMapping("/cases/{id}")
    public ApiResponse<JuryCaseView> caseDetail(@PathVariable Long id) {
        return ApiResponse.ok(juryService.juryCase(id, CurrentUser.id()));
    }

    @PostMapping("/cases/{id}/vote")
    public ApiResponse<JuryVoteResult> vote(@PathVariable Long id, @RequestBody VoteReq request) {
        if (request.vote() == null) {
            throw new BizException("请选择支持买方还是卖方");
        }
        return ApiResponse.ok(juryService.vote(id, CurrentUser.id(), request.vote(), request.reason()));
    }

    @GetMapping("/public-cases")
    public ApiResponse<List<JuryPublicCaseView>> publicCases() {
        return ApiResponse.ok(juryService.publicCases());
    }

    @GetMapping("/public-cases/{id}")
    public ApiResponse<JuryPublicCaseView> publicCase(@PathVariable Long id) {
        return ApiResponse.ok(juryService.publicCase(id));
    }

    /** 旧随机任务兼容接口。 */
    @GetMapping("/tasks")
    public ApiResponse<List<JuryTaskView>> tasks() {
        return ApiResponse.ok(juryService.myTasks(CurrentUser.id()));
    }

    @PostMapping("/tasks/{id}/vote")
    public ApiResponse<JuryTask> legacyVote(@PathVariable Long id, @RequestBody VoteReq request) {
        return ApiResponse.ok(juryService.voteLegacy(id, CurrentUser.id(), request.vote(), request.reason()));
    }
}

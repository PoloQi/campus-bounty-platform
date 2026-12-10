package com.campus.bounty.dispute;

import com.campus.bounty.admin.AdminService;
import com.campus.bounty.common.ApiResponse;
import com.campus.bounty.config.CurrentUser;
import com.campus.bounty.dispute.dto.CaseListRow;
import com.campus.bounty.dispute.dto.CaseStatsView;
import com.campus.bounty.dispute.dto.CaseTimelineView;
import com.campus.bounty.dispute.dto.CaseView;
import com.campus.bounty.dispute.dto.RelationWarning;
import com.campus.bounty.dispute.dto.RuleSuggestion;
import com.campus.bounty.dispute.dto.VerdictReq;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 管理端争议处理。裁决、复核、执行是三个独立动作，
 * 管理员点"复核"时的身份会被服务层与裁决人比对——同一人复核自己签发的单会被拒。
 */
@RestController
@RequestMapping("/api/admin")
@RequiredArgsConstructor
public class AdminCaseController {
    private final AdminService adminService;
    private final DisputeCaseService caseService;
    private final JuryService juryService;
    private final VerdictService verdictService;
    private final RuleSuggestionService suggestionService;
    private final VerdictAppealService verdictAppealService;
    private final CaseTimelineService timelineService;
    private final CaseStatsService statsService;

    /**
     * 判责建议入参：损害程度必填（它是信用扣分档位，不能空），
     * 违约方角色可省略（视同不区分）；子原因与影响范围可选，
     * 不给时用案件自己的事实。
     */
    public record SuggestReq(DamageLevel damageLevel, RuleParty partyRole,
                             SubReasonCode subReasonCode, ImpactScope impactScope) {
    }

    /** 案件队列。不传 queue 等价 pending，兼容旧前端 */
    @GetMapping("/cases")
    public ApiResponse<List<CaseListRow>> queue(@RequestParam(required = false) String queue) {
        adminService.requireStaff(CurrentUser.id());
        return ApiResponse.ok(timelineService.queue(queue));
    }

    /** 判责看板：商责率、逾期率、推翻率，三个比率的分母各不相同 */
    @GetMapping("/cases/stats")
    public ApiResponse<CaseStatsView> caseStats() {
        adminService.requireStaff(CurrentUser.id());
        return ApiResponse.ok(statsService.stats());
    }

    /** 案件时间线：受理、举证、逾期、裁决、复核、处罚、结案 */
    @GetMapping("/cases/{id}/timeline")
    public ApiResponse<CaseTimelineView> timeline(@PathVariable Long id) {
        adminService.requireStaff(CurrentUser.id());
        return ApiResponse.ok(timelineService.timeline(id));
    }

    @GetMapping("/cases/{id}")
    public ApiResponse<CaseView> view(@PathVariable Long id) {
        adminService.requireStaff(CurrentUser.id());
        return ApiResponse.ok(caseService.view(id, CurrentUser.id()));
    }

    /** 揭示真实身份：仅超管，调用成功即代表审计已写入。 */
    @PostMapping("/cases/{id}/reveal-identity")
    public ApiResponse<RevealIdentityView> revealIdentity(@PathVariable Long id,
                                                          @RequestBody(required = false) RevealIdentityReq request) {
        Long adminId = CurrentUser.id();
        adminService.requireAdmin(adminId);
        Long orderId = caseService.revealIdentity(id, adminId,
                request == null ? null : request.reason());
        return ApiResponse.ok(new RevealIdentityView(orderId));
    }

    /** 返回实际开审人数：0 表示还没有陪审员接手，前端据此提示"等待志愿评审" */
    @PostMapping({"/cases/{id}/open-jury", "/cases/{id}/assign-jury"})
    public ApiResponse<Integer> openJury(@PathVariable Long id) {
        adminService.requireStaff(CurrentUser.id());
        return ApiResponse.ok(juryService.openVoting(id));
    }

    @PostMapping("/cases/{id}/verdict")
    public ApiResponse<Verdict> createVerdict(@PathVariable Long id, @Valid @RequestBody VerdictReq request) {
        Long adminId = CurrentUser.id();
        adminService.requireStaff(adminId);
        VerdictFacts facts = request.hasFacts()
                ? new VerdictFacts(request.liability(), request.damageLevel(),
                        request.ruleCode(), request.ruleVersion(), request.ratio())
                : null;
        return ApiResponse.ok(verdictService.create(id, VerdictSource.ADMIN,
                request.releaseAmount(), request.refundAmount(), request.reasonCode(),
                request.comment(), adminId, facts));
    }

    /** 按规则库给出建议责任与金额，只读不落库。 */
    @PostMapping("/cases/{id}/verdict-suggest")
    public ApiResponse<RuleSuggestion> suggest(@PathVariable Long id, @RequestBody SuggestReq request) {
        adminService.requireStaff(CurrentUser.id());
        return ApiResponse.ok(suggestionService.suggest(id, request.damageLevel(), request.partyRole(),
                request.subReasonCode(), request.impactScope()));
    }

    @GetMapping("/verdict-appeals")
    public ApiResponse<List<VerdictAppeal>> verdictAppeals(@RequestParam(required = false) String status) {
        adminService.requireStaff(CurrentUser.id());
        return ApiResponse.ok(verdictAppealService.list(status));
    }

    @PostMapping("/verdict-appeals/{id}/handle")
    public ApiResponse<VerdictAppeal> handleAppeal(@PathVariable Long id,
                                                   @RequestBody VerdictAppealService.AppealDecision decision) {
        Long adminId = CurrentUser.id();
        adminService.requireStaff(adminId);
        return ApiResponse.ok(verdictAppealService.handle(id, adminId, decision));
    }

    @GetMapping("/cases/{id}/verdicts")
    public ApiResponse<List<Verdict>> verdicts(@PathVariable Long id) {
        adminService.requireStaff(CurrentUser.id());
        return ApiResponse.ok(juryService.verdicts(id));
    }

    /** 关联预警：哪些陪审员与当事人有可观测关联 */
    @GetMapping("/cases/{id}/relations")
    public ApiResponse<RelationWarning> relations(@PathVariable Long id) {
        adminService.requireStaff(CurrentUser.id());
        return ApiResponse.ok(caseService.relations(id));
    }

    /** 裁决质量看板：裁决人被驳回率、复核人驳回率 */
    @GetMapping("/verdicts/stats")
    public ApiResponse<VerdictService.VerdictStats> stats() {
        adminService.requireStaff(CurrentUser.id());
        return ApiResponse.ok(verdictService.stats());
    }

    @PostMapping("/verdicts/{id}/review")
    public ApiResponse<Verdict> review(@PathVariable Long id) {
        Long adminId = CurrentUser.id();
        adminService.requireStaff(adminId);
        return ApiResponse.ok(verdictService.review(id, adminId));
    }

    @PostMapping("/verdicts/{id}/reject")
    public ApiResponse<Verdict> reject(@PathVariable Long id, @RequestBody RejectReq request) {
        Long adminId = CurrentUser.id();
        adminService.requireStaff(adminId);
        return ApiResponse.ok(verdictService.reject(id, adminId, request.reason()));
    }

    @PostMapping("/verdicts/{id}/execute")
    public ApiResponse<Verdict> execute(@PathVariable Long id) {
        Long adminId = CurrentUser.id();
        adminService.requireStaff(adminId);
        return ApiResponse.ok(verdictService.execute(id, adminId));
    }

    record RejectReq(String reason) {}

    record RevealIdentityReq(String reason) {}

    record RevealIdentityView(Long orderId) {}
}

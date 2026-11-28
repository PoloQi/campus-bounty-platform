package com.campus.bounty.dispute;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;

/**
 * 争议的两个时钟：举证到期开小法庭、投票到期流判。
 * 与"沉默视为同意"同理——没有超时兜底，案子会一直停在某个状态里等人来点。
 */
@Component
@RequiredArgsConstructor
@Slf4j
class DisputeScheduler {
    private final DisputeCaseRepository caseRepository;
    private final JuryService juryService;
    private final DisputeCaseService caseService;

    @Scheduled(initialDelayString = "${app.dispute.scan-ms:60000}",
            fixedDelayString = "${app.dispute.scan-ms:60000}")
    void sweep() {
        LocalDateTime now = LocalDateTime.now();
        for (DisputeCase dispute : caseRepository.findByStatusAndRespondDeadlineLessThanEqual(
                CaseStatus.EVIDENCE, now)) {
            try {
                // 逾期先打标：无论后面进小法庭还是转管理员，这份事实都要留下
                caseService.markLateRespond(dispute.getId());
                // 只有 L2 会自动开小法庭；L3/L4 等管理员或教师处理，不替人做决定
                if (dispute.getStage() == CaseStage.L2) {
                    juryService.openVoting(dispute.getId());
                } else {
                    // 不能就这么挂着：案件卡在 EVIDENCE 里没有任何人会看到它
                    caseService.escalateEvidenceDeadline(dispute.getId());
                }
            } catch (RuntimeException error) {
                log.error("Unable to close evidence window for case {}", dispute.getId(), error);
            }
        }
        for (DisputeCase dispute : caseRepository.findByStatusAndVoteDeadlineLessThanEqual(
                CaseStatus.VOTING, now)) {
            try {
                juryService.sweepExpired(dispute.getId());
            } catch (RuntimeException error) {
                log.error("Unable to settle expired jury case {}", dispute.getId(), error);
            }
        }
    }
}

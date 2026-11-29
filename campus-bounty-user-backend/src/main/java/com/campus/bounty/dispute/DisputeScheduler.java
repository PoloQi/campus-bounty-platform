package com.campus.bounty.dispute;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 争议的两个时钟：举证到期开小法庭、投票到期流判。
 * 与"沉默视为同意"同理——没有超时兜底，案子会一直停在某个状态里等人来点。
 *
 * <p>S7 起 VOTING 段不再只看「投票截止」，还要看轮次触发点；
 * 只查截止的话递补永远不会发生——它本来就是为了在截止之前多喊一轮人。
 */
@Component
@RequiredArgsConstructor
@Slf4j
class DisputeScheduler {
    /** 单次扫描上限：共享库只有 2 个连接，一轮扫太多会把举证窗口的写入挤在后面 */
    private static final int SWEEP_BATCH = 200;

    private final DisputeCaseRepository caseRepository;
    private final JuryService juryService;
    private final DisputeCaseService caseService;
    private final JuryProperties juryProperties;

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

        List<Long> votingDue = caseRepository.findVotingDueForSweep(now,
                now.minusHours(juryProperties.getRound1AfterHours()),
                now.minusHours(juryProperties.getRound2AfterHours()),
                PageRequest.of(0, SWEEP_BATCH));
        for (Long caseId : votingDue) {
            try {
                juryService.sweepVoting(caseId, now);
            } catch (RuntimeException error) {
                log.error("Unable to settle expired jury case {}", caseId, error);
            }
        }
    }
}

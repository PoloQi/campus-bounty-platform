package com.campus.bounty.dispute;

import com.campus.bounty.dispute.dto.CaseStatsView;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 判责统计。只读聚合，不缓存：这些数字是给管理员看趋势的，
 * 缓存十分钟就会在答辩现场被问"为什么刚结的案子没算进去"。
 */
@Service
@RequiredArgsConstructor
public class CaseStatsService {
    private static final List<VerdictAppealResult> OVERTURN_RESULTS =
            List.of(VerdictAppealResult.OVERTURNED, VerdictAppealResult.PARTIAL);

    private final DisputeCaseRepository caseRepository;
    private final VerdictRepository verdictRepository;
    private final VerdictAppealRepository appealRepository;

    @Transactional(readOnly = true)
    public CaseStatsView stats() {
        List<Verdict> executed = verdictRepository.findByStatus(VerdictStatus.EXECUTED);
        List<DisputeCase> closed = caseRepository.findByStatus(CaseStatus.RESOLVED);

        long sellerLiable = executed.stream()
                .filter(item -> item.getLiability() == Liability.SELLER)
                .count();
        long lateRespond = closed.stream().filter(DisputeCase::isLateRespond).count();
        long overturned = appealRepository.countByResultIn(OVERTURN_RESULTS);

        CaseStatsView view = new CaseStatsView();
        view.setTotalCases(closed.size());
        view.setClosedCases(closed.size());
        view.setExecutedVerdicts(executed.size());
        view.setOverturnedAppeals(overturned);
        view.setSellerLiableRate(percent(sellerLiable, executed.size()));
        view.setLateRespondRate(percent(lateRespond, closed.size()));
        // 分母为 0 时返回 0 而不是 NaN：NaN 会让前端算出 "NaN%" 并让图表整体不渲染
        view.setOverturnRate(percent(overturned, executed.size()));
        view.setByReason(byReason());
        return view;
    }

    private Map<String, Long> byReason() {
        Map<String, Long> counts = new LinkedHashMap<>();
        for (DisputeCase item : caseRepository.findAll()) {
            counts.merge(item.getReasonCode().name(), 1L, Long::sum);
        }
        return counts;
    }

    private double percent(long part, long total) {
        if (total <= 0) {
            return 0.0;
        }
        return Math.round(part * 1000.0 / total) / 10.0;
    }
}

package com.campus.bounty.review;

import com.campus.bounty.credit.UserCreditRepository;
import com.campus.bounty.review.dto.ReviewStatsView;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;

/** 评价治理统计。 */
@Service
@RequiredArgsConstructor
public class ReviewStatsService {
    private final ReviewRepository reviewRepository;
    private final ReviewAppealRepository appealRepository;
    private final UserCreditRepository userCreditRepository;

    @Transactional(readOnly = true)
    public ReviewStatsView stats() {
        ReviewStatsView view = new ReviewStatsView();
        view.setPendingAppeals(appealRepository.countByStatus(ReviewAppeal.STATUS_PENDING));
        view.setHandledAppeals(appealRepository.countByStatus(ReviewAppeal.STATUS_HANDLED));
        view.setUpheldAppeals(appealRepository.countByResult(ReviewAppeal.RESULT_UPHELD)
                + appealRepository.countByResult(ReviewAppeal.RESULT_FOLD_OR_HIDE));
        view.setRiskyReviews(reviewRepository.countByStatus(ReviewStatus.PENDING));
        view.setFoldedReviews(reviewRepository.countByStatus(ReviewStatus.FOLDED));
        view.setHiddenReviews(reviewRepository.countByStatus(ReviewStatus.HIDDEN));
        view.setAverageScore(reviewRepository.averageVisibleScore());
        view.setTierCounts(tierCounts());
        return view;
    }

    /**
     * 各档人数用「≥ 档位下限」的累计值相减得到。
     *
     * <p>不写成 countBetween(6.0, 9.9) 这种硬端点：档位边界定义在 {@code FulfilTier} 里，
     * 端点在这里再抄一遍，将来调档位就会出现「权益按新档、统计按旧档」的静默错位。
     */
    private Map<String, Long> tierCounts() {
        long total = userCreditRepository.count();
        long excellent = userCreditRepository.countByFulfilPointsGreaterThanEqual(new BigDecimal("10.0"));
        long goodOrBetter = userCreditRepository.countByFulfilPointsGreaterThanEqual(new BigDecimal("6.0"));
        long limitedOrBetter = userCreditRepository.countByFulfilPointsGreaterThanEqual(new BigDecimal("3.0"));
        long severeOrBetter = userCreditRepository.countByFulfilPointsGreaterThanEqual(BigDecimal.ZERO);

        Map<String, Long> counts = new LinkedHashMap<>();
        counts.put("EXCELLENT", excellent);
        counts.put("GOOD", goodOrBetter - excellent);
        counts.put("LIMITED", limitedOrBetter - goodOrBetter);
        counts.put("SEVERE", severeOrBetter - limitedOrBetter);
        counts.put("BLOCKED", total - severeOrBetter);
        return counts;
    }
}

package com.campus.bounty.credit;

import com.campus.bounty.common.BizException;
import com.campus.bounty.credit.dto.CreditEventRow;
import com.campus.bounty.credit.dto.UserCreditView;
import com.campus.bounty.user.User;
import com.campus.bounty.user.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * 组装信用主页。
 *
 * <p>只读，且缺快照时按先验兜底——信用页不能因为一行数据缺失就 500。
 */
@Service
@RequiredArgsConstructor
public class CreditViewService {
    private static final int RECENT_EVENTS = 20;

    private final UserRepository userRepository;
    private final UserCreditRepository userCreditRepository;
    private final CreditEventRepository creditEventRepository;
    private final FulfilService fulfilService;

    @Transactional(readOnly = true)
    public UserCreditView view(Long targetUserId, Long viewerId) {
        User user = userRepository.findById(targetUserId)
                .orElseThrow(() -> new BizException("用户不存在"));
        FulfilService.Summary summary = fulfilService.summaryOf(targetUserId);

        UserCreditView view = new UserCreditView();
        view.setUserId(targetUserId);
        view.setNickname(user.getNickname() == null ? user.getUsername() : user.getNickname());
        // 样本量不足时连数字都不下发，前端不可能漏藏
        view.setShowScore(summary.showScore());
        view.setCreditScore(summary.showScore() ? summary.repute() : null);
        view.setReviewCount(summary.reviewCount());
        view.setFulfilPoints(summary.fulfilPoints());
        view.setFulfilTier(summary.tier().name());
        // 缺行时这些统计就是初值，而不是把 null 一路传给页面
        UserCredit credit = userCreditRepository.findByUserId(targetUserId).orElse(null);
        view.setOrdersCompleted(credit == null ? 0 : credit.getOrdersCompleted());
        view.setOntimeRate(credit == null ? null : credit.getOntimeRate());
        view.setDisputeRate(credit == null ? null : credit.getDisputeRate());
        if (targetUserId.equals(viewerId)) {
            view.setRecentEvents(creditEventRepository
                    .findByUserIdOrderByIdDesc(targetUserId, PageRequest.of(0, RECENT_EVENTS)).getContent()
                    .stream().map(CreditEventRow::of).toList());
        }
        return view;
    }
}

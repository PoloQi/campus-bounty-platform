package com.campus.bounty.credit;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.YearMonth;
import java.util.Optional;

/**
 * 履约分（12 分制安准卡）的唯一写入口。
 *
 * <p>刻意不注入 WalletService：履约分只用「接单上限、发布额度、曝光、陪审资格」表达后果，
 * 一分都不对应钱。培训加分若发钱、超时若罚款，性质就变成平台对学生行使处罚权，
 * 那是合规红线（见 S6 计划 Global Constraints）。
 */
@Service
@RequiredArgsConstructor
public class FulfilService {
    private final UserCreditRepository userCreditRepository;
    private final CreditEventRepository creditEventRepository;
    private final CreditProperties properties;

    /**
     * 取快照，缺行则补。
     *
     * <p>缺行不代表低分，按满配处理：S6 之前的存量用户没做过任何错事，
     * 不能因为迁移没覆盖到就被限单。补行同时保住「t_user_credit 行数 == 用户数」这条不变量。
     */
    @Transactional
    public UserCredit ensure(Long userId) {
        Optional<UserCredit> existing = userCreditRepository.findByUserId(userId);
        if (existing.isPresent()) {
            return existing.get();
        }
        UserCredit created = newSnapshot(userId);
        return userCreditRepository.save(created);
    }

    /** 新快照的初值：先验均值 + 满额履约分 + 当月 */
    public UserCredit newSnapshot(Long userId) {
        UserCredit credit = new UserCredit();
        credit.setUserId(userId);
        credit.setCreditScore(properties.getPriorMean());
        credit.setFulfilPoints(properties.getResetBaseline());
        credit.setPointMonth(YearMonth.now().toString());
        return credit;
    }

    /** 账本恒等式校验用：某条轨上全部实际生效增量之和 */
    public BigDecimal ledgerSum(Long userId, String track) {
        BigDecimal sum = creditEventRepository.sumDelta(userId, track);
        return sum == null ? BigDecimal.ZERO : sum;
    }
}

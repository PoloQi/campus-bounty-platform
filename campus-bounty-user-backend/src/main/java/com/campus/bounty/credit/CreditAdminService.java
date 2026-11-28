package com.campus.bounty.credit;

import com.campus.bounty.admin.AdminAuditService;
import com.campus.bounty.common.BizException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 信用中心的写操作。
 *
 * <p>单独成 service 而不是写在控制器里，是因为 {@code AdminAuditService.record} 是
 * {@code Propagation.MANDATORY}——它要求调用方已在事务里；而批量重算又绝不能整个包在
 * 一个事务中（共享库只有 2 个连接）。两边都需要一个短事务边界，这里就是那个边界。
 */
@Service
@RequiredArgsConstructor
public class CreditAdminService {
    private final FulfilService fulfilService;
    private final AdminAuditService adminAuditService;

    @Transactional
    public Long grantTrainingBonus(Long userId, String note, Long adminId) {
        if (note == null || note.strip().length() < 4) {
            throw new BizException("授予培训加分必须写明理由");
        }
        UserCredit credit = fulfilService.grantTrainingBonus(userId, note.strip());
        adminAuditService.record(adminId, "GRANT_TRAINING_BONUS", "USER", userId,
                "授予培训加分，当前履约分 " + credit.getFulfilPoints().toPlainString());
        return credit.getId();
    }

    @Transactional
    public void auditRecalc(Long adminId, int scanned, int changed, long elapsedMs) {
        adminAuditService.record(adminId, "RECALC_CREDIT", "CREDIT", null,
                "重算 " + scanned + " 人，更新 " + changed + " 人，耗时 " + elapsedMs + "ms");
    }
}

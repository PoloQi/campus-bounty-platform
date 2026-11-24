package com.campus.bounty.dispute;

import com.campus.bounty.admin.AdminAuditService;
import com.campus.bounty.common.BizException;
import com.campus.bounty.dispute.dto.RuleUpdateReq;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;

/**
 * 规则库管理。三件事必须同时发生，少一件都会让规则库失去可信度：
 * 写新值、版本 +1 存快照、记审计。
 *
 * <p>只允许改比例 / 责任归属 / 是否启用。rule_code、reason_code、damage_level、party_role
 * 是规则的身份，改了等于换一条规则，历史裁决的 (rule_code, rule_version) 会指向别的东西。
 */
@Service
@RequiredArgsConstructor
public class RuleAdminService {
    /** 少于 4 个字的理由基本等于没写（"改改"、"调整"），留了也回答不了问题 */
    private static final int MIN_NOTE_LENGTH = 4;

    private final RuleCatalogRepository ruleRepository;
    private final RuleCatalogHistoryRepository historyRepository;
    private final AdminAuditService audit;

    public List<RuleCatalog> list() {
        return ruleRepository.findAllByOrderByReasonCodeAscDamageLevelAscPartyRoleAsc();
    }

    public List<RuleCatalogHistory> history(String ruleCode) {
        if (ruleCode == null || ruleCode.isBlank()) {
            throw new BizException("请指定规则标识");
        }
        return historyRepository.findByRuleCodeOrderByIdDesc(ruleCode);
    }

    @Transactional
    public RuleCatalog update(String ruleCode, RuleUpdateReq request, Long adminId) {
        if (adminId == null) {
            throw new BizException("缺少操作人");
        }
        if (request == null) {
            throw new BizException("缺少调整内容");
        }
        String note = request.note() == null ? "" : request.note().strip();
        if (note.length() < MIN_NOTE_LENGTH) {
            throw new BizException("请填写调整理由（至少 " + MIN_NOTE_LENGTH + " 个字）");
        }
        BigDecimal requestedRatio = request.defaultRatio();
        if (requestedRatio != null && !isValidRatio(requestedRatio)) {
            throw new BizException("退款比例必须在 0 到 1 之间，且最多两位小数");
        }

        RuleCatalog rule = ruleRepository.findByRuleCode(ruleCode)
                .orElseThrow(() -> new BizException("规则不存在：" + ruleCode));

        BigDecimal oldRatio = rule.getDefaultRatio();
        Liability oldLiability = rule.getDefaultLiability();
        boolean oldEnabled = rule.isEnabled();

        BigDecimal newRatio = requestedRatio == null ? oldRatio : requestedRatio;
        Liability newLiability = request.defaultLiability() == null ? oldLiability : request.defaultLiability();
        boolean newEnabled = request.enabled() == null ? oldEnabled : request.enabled();

        // 同一个值再提交一次也算「一次变更」的话，版本号会被人手抖刷成 12，历史就没法看了
        if (newRatio.compareTo(oldRatio) == 0 && newLiability == oldLiability && newEnabled == oldEnabled) {
            throw new BizException("规则未发生变化，无需调整");
        }

        rule.setDefaultRatio(newRatio);
        rule.setDefaultLiability(newLiability);
        rule.setEnabled(newEnabled);
        rule.setVersion(rule.getVersion() + 1);
        rule.setUpdatedBy(adminId);
        RuleCatalog saved = ruleRepository.save(rule);

        RuleCatalogHistory snapshot = new RuleCatalogHistory();
        snapshot.setRuleCode(saved.getRuleCode());
        snapshot.setVersion(saved.getVersion());
        snapshot.setOldRatio(oldRatio);
        snapshot.setNewRatio(newRatio);
        snapshot.setOldLiability(oldLiability);
        snapshot.setNewLiability(newLiability);
        snapshot.setOldEnabled(oldEnabled);
        snapshot.setNewEnabled(newEnabled);
        snapshot.setChangedBy(adminId);
        snapshot.setNote(note);
        historyRepository.save(snapshot);

        audit.record(adminId, "UPDATE_RULE", "RULE", saved.getId(),
                describe(saved, oldRatio, oldLiability, oldEnabled, note));
        return saved;
    }

    private boolean isValidRatio(BigDecimal ratio) {
        if (ratio.signum() < 0 || ratio.compareTo(BigDecimal.ONE) > 0) {
            return false;
        }
        // 0.340 视同 0.34 可接受；0.305 不行——库里是 DECIMAL(5,2)，第三位会被静默截断
        return ratio.stripTrailingZeros().scale() <= 2;
    }

    private String describe(RuleCatalog rule, BigDecimal oldRatio, Liability oldLiability,
                            boolean oldEnabled, String note) {
        List<String> changes = new ArrayList<>();
        if (rule.getDefaultRatio().compareTo(oldRatio) != 0) {
            changes.add(ratioText(oldRatio) + " -> " + ratioText(rule.getDefaultRatio()));
        }
        if (rule.getDefaultLiability() != oldLiability) {
            changes.add(oldLiability + " -> " + rule.getDefaultLiability());
        }
        if (rule.isEnabled() != oldEnabled) {
            changes.add("enabled " + oldEnabled + " -> " + rule.isEnabled());
        }
        return rule.getRuleCode() + ": " + String.join(", ", changes) + "（" + note + "）";
    }

    private String ratioText(BigDecimal ratio) {
        return ratio.setScale(2, RoundingMode.HALF_UP).toPlainString();
    }
}

package com.campus.bounty.dispute;

import com.campus.bounty.common.BizException;
import com.campus.bounty.dispute.dto.RuleUpdateReq;
import com.campus.bounty.user.User;
import com.campus.bounty.user.UserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * S5-01 规则库可加载 + 管理端调比例。
 *
 * <p>两个必须守住的点：
 * <ul>
 *   <li>种子里的 FORCE_MAJEURE / NO_EVIDENCE 不是账单争议类型，若 reason_code 还映射成枚举，
 *       整个规则库在启动时就会崩——而 {@link RuleSuggestionTest} 自己造规则，永远测不出来。</li>
 *   <li>改比例不是改一个数字，是改了一个判罚口径：必须版本 +1、写快照、写审计。</li>
 * </ul>
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class RuleCatalogAdminTest {
    @Autowired RuleCatalogRepository ruleRepository;
    @Autowired RuleCatalogHistoryRepository historyRepository;
    @Autowired RuleAdminService ruleAdminService;
    @Autowired UserRepository userRepository;
    @Autowired JdbcTemplate jdbcTemplate;

    @Test
    void pseudo_reason_codes_load_without_enum_error() {
        List<RuleCatalog> all = ruleRepository.findAll();

        assertTrue(all.stream().anyMatch(r -> "FORCE_MAJEURE".equals(r.getReasonCode())),
                "FORCE_MAJEURE 是保留伪值，不能要求它是 ReasonCode 枚举");
        assertTrue(all.stream().anyMatch(r -> "NO_EVIDENCE".equals(r.getReasonCode())),
                "NO_EVIDENCE 是保留伪值，不能要求它是 ReasonCode 枚举");
        assertEquals(17, all.size(), "规则库应为 15 条业务规则 + 2 条系统兜底");
    }

    @Test
    void update_writes_version_snapshot_and_audit() {
        RuleCatalog before = ruleRepository.findByRuleCode("LATE_MODERATE").orElseThrow();
        int oldVersion = before.getVersion();

        ruleAdminService.update("LATE_MODERATE",
                new RuleUpdateReq(new BigDecimal("0.40"), Liability.SELLER, true, "答辩演示：30% 调到 40%"),
                adminId());

        RuleCatalog after = ruleRepository.findByRuleCode("LATE_MODERATE").orElseThrow();
        assertEquals(oldVersion + 1, after.getVersion());
        assertEquals(0, after.getDefaultRatio().compareTo(new BigDecimal("0.40")));

        List<RuleCatalogHistory> snapshots = historyRepository.findByRuleCodeOrderByIdDesc("LATE_MODERATE");
        assertTrue(snapshots.stream().anyMatch(h -> h.getOldRatio().compareTo(new BigDecimal("0.30")) == 0
                        && h.getNewRatio().compareTo(new BigDecimal("0.40")) == 0),
                "必须留下 0.30 -> 0.40 的快照，否则历史裁决无法复现");
        assertEquals(oldVersion + 1, snapshots.get(0).getVersion());

        Integer audits = jdbcTemplate.queryForObject(
                "select count(*) from t_admin_log where action = 'UPDATE_RULE' and target_id = ?",
                Integer.class, after.getId());
        assertEquals(1, audits, "调比例必须留审计，事后能回答是谁在什么时候改的");
    }

    @Test
    void ratio_out_of_range_is_rejected() {
        assertThrows(BizException.class, () -> ruleAdminService.update("LATE_MODERATE",
                new RuleUpdateReq(new BigDecimal("1.20"), Liability.SELLER, true, "越界比例"),
                adminId()), "比例不能超过 1");

        assertThrows(BizException.class, () -> ruleAdminService.update("LATE_MODERATE",
                new RuleUpdateReq(new BigDecimal("-0.10"), Liability.SELLER, true, "负比例"),
                adminId()), "比例不能为负");

        assertThrows(BizException.class, () -> ruleAdminService.update("LATE_MODERATE",
                new RuleUpdateReq(new BigDecimal("0.305"), Liability.SELLER, true, "三位小数"),
                adminId()), "比例最多两位小数");

        RuleCatalog unchanged = ruleRepository.findByRuleCode("LATE_MODERATE").orElseThrow();
        assertEquals(0, unchanged.getDefaultRatio().compareTo(new BigDecimal("0.30")),
                "被拒的请求不能改到库里");
    }

    @Test
    void change_without_note_is_rejected() {
        int oldVersion = ruleRepository.findByRuleCode("LATE_MINOR").orElseThrow().getVersion();

        assertThrows(BizException.class, () -> ruleAdminService.update("LATE_MINOR",
                new RuleUpdateReq(new BigDecimal("0.20"), Liability.SELLER, true, "  "),
                adminId()), "没有理由的调比例等于没有留痕");

        assertEquals(oldVersion,
                ruleRepository.findByRuleCode("LATE_MINOR").orElseThrow().getVersion());
    }

    @Test
    void history_and_list_are_admin_readable() {
        ruleAdminService.update("QUALITY_MAJOR",
                new RuleUpdateReq(new BigDecimal("0.60"), Liability.SELLER, true, "质量瑕疵口径收紧"),
                adminId());

        assertEquals(17, ruleAdminService.list().size());
        assertNotNull(ruleAdminService.history("QUALITY_MAJOR").get(0).getNote());
    }

    private Long adminId() {
        User admin = userRepository.findByUsername("admin").orElseThrow();
        return admin.getId();
    }
}

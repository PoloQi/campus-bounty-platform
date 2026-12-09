package com.campus.bounty.assistant;

import com.campus.bounty.credit.FulfilTier;
import com.campus.bounty.dispute.CaseStage;
import com.campus.bounty.dispute.CaseStatus;
import com.campus.bounty.dispute.CaseType;
import com.campus.bounty.dispute.Liability;
import com.campus.bounty.dispute.PartyRole;
import com.campus.bounty.dispute.ReasonCode;
import com.campus.bounty.trade.RefundClaimScope;
import com.campus.bounty.trade.RefundClaimStatus;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.regex.Pattern;

/**
 * 枚举中文化与格式化。
 *
 * <p>三道纪律：
 * <ol>
 *   <li>未知枚举值一律给「其他」，绝不把内部枚举名（{@code AUTO_REFUNDED}）糊到用户脸上；</li>
 *   <li>金额只在这里拼，统一 {@code ¥} + 两位小数；</li>
 *   <li>用户可控文本（备注、店铺名、审核意见）先清洗再截断——它们会进 Prompt，
 *       也会进卡片，两处都不能容忍换行、控制符、{@code system:} 与反引号。</li>
 * </ol>
 */
public final class AssistantLabels {
    private static final DateTimeFormatter MINUTE = DateTimeFormatter.ofPattern("MM-dd HH:mm");
    private static final Pattern CONTROLS = Pattern.compile("[\\p{Cntrl}\\u200B-\\u200F\\u202A-\\u202E]");
    private static final Pattern PROMPT_MARKER = Pattern.compile("(?i)\\b(system|assistant|user)\\s*[:：]");
    private static final String ELLIPSIS = "…";

    private AssistantLabels() {
    }

    // ---------------------------------------------------------------- 格式化

    public static String money(BigDecimal value) {
        return "¥" + (value == null ? "0.00" : value.setScale(2, RoundingMode.HALF_UP).toPlainString());
    }

    /** 带符号金额；0 显示为 ¥0.00 而不是 +¥0.00，避免出现「一分没动也叫收入」的误读 */
    public static String signedMoney(BigDecimal value) {
        if (value == null || value.signum() == 0) {
            return money(value);
        }
        return value.signum() > 0
                ? "+" + money(value)
                : "-" + money(value.abs());
    }

    public static String time(LocalDateTime value) {
        return value == null ? "—" : MINUTE.format(value);
    }

    public static String score(BigDecimal value) {
        return value == null ? "—" : value.setScale(2, RoundingMode.HALF_UP).toPlainString() + " 分";
    }

    public static String points(BigDecimal value) {
        if (value == null) {
            return "—";
        }
        BigDecimal trimmed = value.stripTrailingZeros();
        String plain = trimmed.scale() <= 0 ? trimmed.toBigInteger().toString() : trimmed.toPlainString();
        return plain + " 分";
    }

    /**
     * 清洗 + 截断用户可控文本。
     *
     * <p>{@code system:} 换成全角冒号而不是删掉——删掉会让「system 提示」变成合法中文词，
     * 反而看不出原文被改过。
     */
    public static String clean(String text, int max) {
        if (text == null || text.isBlank()) {
            return null;
        }
        String value = CONTROLS.matcher(text).replaceAll(" ").replace("`", "'").strip();
        value = PROMPT_MARKER.matcher(value).replaceAll("$1：");
        value = value.replaceAll("\\s+", " ");
        if (max > 0) {
            value = truncate(value, max);
        }
        return value.isBlank() ? null : value;
    }

    public static String truncate(String text, int max) {
        if (text == null) {
            return null;
        }
        if (max <= 0 || text.length() <= max) {
            return text;
        }
        int keep = Math.max(0, max - 1);
        return text.substring(0, keep) + ELLIPSIS;
    }

    /**
     * 把模型偶尔吐出的 Markdown 标记压回纯文本。
     *
     * <p>前端是纯文本插值（绝不用 v-html），所以 `**24 小时**` 会原样显示成星号。
     * 提示词里已经禁止了 Markdown，但模型的服从性不是 100%——与其反复调提示词，
     * 不如在出口做一次确定性清洗，让「星号」这件事彻底不会出现在用户眼前。
     *
     * <p>只动标记，不动内容：链接保留文字、标题只去井号、无序列表统一成中点。
     */
    public static String plainText(String text) {
        if (text == null) {
            return "";
        }
        String value = text.replace("**", "").replace("__", "");
        value = value.replaceAll("(?m)^\\s{0,3}#{1,6}\\s*", "");
        value = value.replaceAll("\\[([^\\]\\n]{1,80})]\\((?:https?://|#)[^)\\n]{0,200}\\)", "$1");
        value = value.replaceAll("(?m)^\\s*[-*+]\\s+", "· ");
        return value.strip();
    }

    // ---------------------------------------------------------------- 枚举

    public static String walletType(String type) {
        if (type == null) {
            return "其他";
        }
        return switch (type) {
            case "RECHARGE" -> "充值";
            case "FREEZE" -> "冻结";
            case "UNFREEZE" -> "解冻";
            case "PAY" -> "支出";
            case "INCOME" -> "收入";
            case "REFUND" -> "退款";
            case "RECLAIM" -> "追偿";
            case "PENALTY" -> "处罚扣款";
            default -> "其他";
        };
    }

    public static String refundStatus(RefundClaimStatus status) {
        if (status == null) {
            return "其他";
        }
        return switch (status) {
            case PENDING -> "等待对方答复";
            case AGREED -> "已同意并退款";
            case AUTO_REFUNDED -> "超时自动退款";
            case REJECTED -> "已拒绝";
            case WITHDRAWN -> "已撤回";
            case ESCALATED -> "已升级为争议案件";
        };
    }

    public static String refundScope(RefundClaimScope scope) {
        if (scope == null) {
            return "其他";
        }
        return switch (scope) {
            case ONGOING -> "进行中退款";
            case AFTER_SALE -> "售后退款";
        };
    }

    public static String disputeStatus(CaseStatus status) {
        if (status == null) {
            return "其他";
        }
        return switch (status) {
            case OPEN -> "已受理";
            case EVIDENCE -> "举证中";
            case VOTING -> "小法庭投票中";
            case VERDICT -> "裁决待复核";
            case RESOLVED -> "已结案";
            case WITHDRAWN -> "已撤回";
            case ESCALATED -> "已升级处理";
        };
    }

    public static String disputeStage(CaseStage stage) {
        if (stage == null) {
            return "其他";
        }
        return switch (stage) {
            case L1 -> "规则自动裁决";
            case L2 -> "校园小法庭";
            case L3 -> "管理员复核";
            case L4 -> "教师终审";
        };
    }

    public static String caseType(CaseType type) {
        if (type == null) {
            return "其他";
        }
        return switch (type) {
            case APPEAL -> "交易争议";
            case AFTER_SALE -> "售后争议";
            case RECLAIM -> "退款追回";
        };
    }

    public static String liability(Liability liability) {
        if (liability == null) {
            return "尚未判定";
        }
        return switch (liability) {
            case SELLER -> "接单者责任";
            case BUYER -> "买家责任";
            case BOTH -> "双方各担一部分";
            case FORCE_MAJEURE -> "不可抗力";
            case UNDETERMINED -> "责任未定";
        };
    }

    public static String reason(ReasonCode code) {
        if (code == null) {
            return "其他";
        }
        return switch (code) {
            case NOT_DELIVERED -> "未按约定交付";
            case MISMATCH -> "内容与描述不符";
            case QUALITY -> "质量问题";
            case OFF_PLATFORM -> "引导私下交易";
            case LATE -> "超时交付";
            case DAMAGE -> "物品损坏或丢失";
            case NO_SHOW -> "爽约未到场";
            case ABUSE -> "恶意申诉";
            case OTHER -> "其他";
        };
    }

    public static String partyRole(PartyRole role) {
        if (role == null) {
            return "当事人";
        }
        return role == PartyRole.BUYER ? "买家" : "接单者";
    }

    /** 服务者状态。null 表示从未申请，这是「未申请」而不是「审核中」 */
    public static String providerStatus(String status) {
        if (status == null) {
            return "未申请";
        }
        return switch (status) {
            case "PENDING" -> "审核中";
            case "APPROVED" -> "已通过";
            case "REJECTED" -> "已驳回";
            case "SUSPENDED" -> "已暂停";
            default -> "其他";
        };
    }

    public static String tier(FulfilTier tier) {
        if (tier == null) {
            return "其他";
        }
        return switch (tier) {
            case EXCELLENT -> "优秀";
            case GOOD -> "良好";
            case LIMITED -> "受限";
            case SEVERE -> "严重受限";
            case BLOCKED -> "仅可接小额单";
        };
    }

    /** 档位描述：中文名 + 原始枚举名，便于与页面上的档位标记对上 */
    public static String tierWithCode(FulfilTier tier) {
        return tier == null ? "其他" : tier(tier) + "（" + tier.name() + "）";
    }
}

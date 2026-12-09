package com.campus.bounty.assistant;

import com.campus.bounty.assistant.dto.AssistantChatReq;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 意图规划：把「一句话」翻译成「本次最多读哪两个模块」。
 *
 * <p>纯函数、不访问数据库、不调用模型。原因是可预测：同一个问题必须永远预取同一组数据，
 * 否则测试写不出来，线上出问题也无从复现。
 *
 * <p>判定顺序（与方案 §5.1 一致）：
 * <ol>
 *   <li>模块关键词计分：命中强关键词记 2，否则命中弱关键词记 1；</li>
 *   <li>数据线索：强线索（我的、查、进度、到哪…）足以触发预取；</li>
 *   <li>规则线索（怎么、如何、条件、区别…）用于<b>抑制</b>误预取——
 *       「退款怎么申请」是规则问题，不该去翻你的退款单；</li>
 *   <li>追问（「那还差多少」）复用上一句里的模块；</li>
 *   <li>页面兜底：在钱包页问「余额呢」时按页面补一个模块。</li>
 * </ol>
 */
@Component
public class AssistantContextPlanner {

    private static final List<String> WALLET_STRONG = List.of("余额", "钱包", "流水", "冻结", "到账");
    private static final List<String> WALLET_WEAK = List.of("钱", "资金", "收入", "支出", "入账", "提现");

    private static final List<String> CREDIT_STRONG = List.of(
            "信用分", "口碑分", "履约分", "信用", "达人榜", "达人", "档位", "开店", "店铺", "服务者");
    private static final List<String> CREDIT_WEAK = List.of(
            "分数", "资格", "评价数", "完成单量", "接单上限", "发布额度", "陪审", "评审", "排名", "等级");

    private static final List<String> REFUND_STRONG = List.of(
            "退款", "售后", "争议", "小法庭", "申诉", "协商", "追回", "赔付", "仲裁");
    private static final List<String> REFUND_WEAK = List.of("案件", "进度", "处理结果", "结果");

    /** 强数据线索：出现任意一个，就说明用户在问「我的数据」而不是「规则」 */
    private static final List<String> STRONG_CLUES = List.of(
            "我的", "我", "查", "看看", "看一下", "进度", "状态", "到哪", "还差", "差多少",
            "够不够", "到了吗", "退了吗", "到账", "多少", "几单", "还有");
    private static final List<String> WEAK_CLUES = List.of("余额", "钱", "资金", "分数", "资格", "等级");

    /** 规则线索：命中即认为这是「问规则」，除非同时命中强数据线索 */
    private static final List<String> RULE_CLUES = List.of(
            "怎么", "如何", "为什么", "是什么", "规则", "流程", "多久", "几天", "条件", "区别",
            "标准", "要求", "需要什么", "能不能", "可不可以", "吗");

    private static final List<String> PROVIDER_HINTS = List.of(
            "开店", "店铺", "服务者", "挂牌", "档期", "上架", "封面", "审核", "发布服务", "暂停资格");
    private static final List<String> CREDIT_HINTS = List.of(
            "信用", "口碑", "履约", "达人", "档位", "评价", "分数", "接单上限", "发布额度", "陪审", "评审");

    private final AssistantProperties properties;

    public AssistantContextPlanner(AssistantProperties properties) {
        this.properties = properties;
    }

    /**
     * @param modules     本次要读的模块，按「得分 → 首次出现位置 → 枚举顺序」排序
     * @param creditParts CREDIT_PROVIDER 内部的片段，最多两个
     * @param dropped     命中了但被名额挤掉的模块，Prompt 要注明「未读取」
     */
    public record Plan(List<AssistantContextModule> modules, List<CreditProviderPart> creditParts,
                       List<AssistantContextModule> dropped) {

        public static Plan empty() {
            return new Plan(List.of(), List.of(), List.of());
        }

        public boolean isEmpty() {
            return modules.isEmpty();
        }
    }

    public Plan plan(String message, String page, List<AssistantChatReq.History> history) {
        String text = message == null ? "" : message.strip();
        if (text.isEmpty()) {
            return Plan.empty();
        }
        boolean strongClue = containsAny(text, STRONG_CLUES);
        boolean weakClue = containsAny(text, WEAK_CLUES);
        boolean ruleClue = containsAny(text, RULE_CLUES);

        List<Candidate> candidates = new ArrayList<>();
        for (AssistantContextModule module : AssistantContextModule.values()) {
            int score = score(text, module);
            if (score == 0) {
                continue;
            }
            boolean take = strongClue || (weakClue && !ruleClue);
            if (take) {
                candidates.add(new Candidate(module, score, text.indexOf(firstKeyword(text, module))));
            }
        }

        if (candidates.isEmpty() && isFollowUp(text)) {
            String previous = lastUserMessage(history);
            if (!previous.isEmpty()) {
                for (AssistantContextModule module : AssistantContextModule.values()) {
                    int score = score(previous, module);
                    if (score > 0) {
                        candidates.add(new Candidate(module, score, 0));
                    }
                }
            }
        }

        AssistantContextModule pageModule = pageModule(page);
        if (pageModule != null && !contains(candidates, pageModule)
                && (strongClue || (text.length() <= 20 && !ruleClue))) {
            candidates.add(new Candidate(pageModule, 1, text.length()));
        }

        if (candidates.isEmpty()) {
            return Plan.empty();
        }

        candidates.sort(Comparator.comparingInt(Candidate::score).reversed()
                .thenComparingInt(Candidate::index)
                .thenComparing(candidate -> candidate.module().ordinal()));

        int maxModules = Math.max(1, properties.getContextMaxModules());
        List<AssistantContextModule> kept = new ArrayList<>();
        List<AssistantContextModule> dropped = new ArrayList<>();
        for (Candidate candidate : candidates) {
            if (kept.size() < maxModules) {
                kept.add(candidate.module());
            } else {
                dropped.add(candidate.module());
            }
        }
        if (!properties.isContextEnabled()) {
            return new Plan(List.of(), List.of(), List.of());
        }
        return new Plan(List.copyOf(kept), creditParts(text, page, kept), List.copyOf(dropped));
    }

    /**
     * CREDIT_PROVIDER 内部选片段：问「我能开店吗」读店铺，问「我的信用分」读信用。
     *
     * <p>两个都没命中时默认读信用——「我的资格」这类说法更常指信用而不是店铺。
     */
    private List<CreditProviderPart> creditParts(String text, String page, List<AssistantContextModule> modules) {
        if (!modules.contains(AssistantContextModule.CREDIT_PROVIDER)) {
            return List.of();
        }
        Set<CreditProviderPart> parts = new LinkedHashSet<>();
        boolean providerHint = containsAny(text, PROVIDER_HINTS) || "provider".equals(page)
                || "store".equals(page) || "publish-service".equals(page);
        boolean creditHint = containsAny(text, CREDIT_HINTS) || "credit".equals(page) || "takers".equals(page);
        if (creditHint) {
            parts.add(CreditProviderPart.CREDIT);
        }
        if (providerHint) {
            parts.add(CreditProviderPart.PROVIDER);
        }
        if (parts.isEmpty()) {
            parts.add(CreditProviderPart.CREDIT);
        }
        return List.copyOf(parts);
    }

    private int score(String text, AssistantContextModule module) {
        List<String> strong = switch (module) {
            case WALLET -> WALLET_STRONG;
            case CREDIT_PROVIDER -> CREDIT_STRONG;
            case REFUND_DISPUTE -> REFUND_STRONG;
        };
        if (containsAny(text, strong)) {
            return 2;
        }
        List<String> weak = switch (module) {
            case WALLET -> WALLET_WEAK;
            case CREDIT_PROVIDER -> CREDIT_WEAK;
            case REFUND_DISPUTE -> REFUND_WEAK;
        };
        return containsAny(text, weak) ? 1 : 0;
    }

    private String firstKeyword(String text, AssistantContextModule module) {
        List<String> keywords = switch (module) {
            case WALLET -> WALLET_STRONG;
            case CREDIT_PROVIDER -> CREDIT_STRONG;
            case REFUND_DISPUTE -> REFUND_STRONG;
        };
        String best = null;
        for (String keyword : keywords) {
            if (text.contains(keyword) && (best == null || text.indexOf(keyword) < text.indexOf(best))) {
                best = keyword;
            }
        }
        return best == null ? text : best;
    }

    private AssistantContextModule pageModule(String page) {
        if (page == null) {
            return null;
        }
        return switch (page) {
            case "wallet" -> AssistantContextModule.WALLET;
            case "credit", "takers", "provider", "store", "publish-service" -> AssistantContextModule.CREDIT_PROVIDER;
            case "orders", "order", "case", "jury" -> AssistantContextModule.REFUND_DISPUTE;
            default -> null;
        };
    }

    /** 追问：短句且带「那/还」或落在「还差多少 / 到哪 / 多久」这类省略句式上 */
    private boolean isFollowUp(String text) {
        if (text.length() > 16) {
            return false;
        }
        return text.startsWith("那") || text.startsWith("还") || text.startsWith("呢")
                || text.contains("还差") || text.contains("差多少") || text.contains("到哪")
                || text.endsWith("呢") || text.endsWith("呢？") || text.endsWith("呢?");
    }

    private String lastUserMessage(List<AssistantChatReq.History> history) {
        if (history == null) {
            return "";
        }
        for (int i = history.size() - 1; i >= 0; i--) {
            AssistantChatReq.History item = history.get(i);
            if (item != null && "user".equals(item.role()) && item.content() != null) {
                return item.content();
            }
        }
        return "";
    }

    private boolean contains(List<Candidate> candidates, AssistantContextModule module) {
        return candidates.stream().anyMatch(candidate -> candidate.module() == module);
    }

    private boolean containsAny(String text, List<String> keywords) {
        for (String keyword : keywords) {
            if (text.contains(keyword)) {
                return true;
            }
        }
        return false;
    }

    private record Candidate(AssistantContextModule module, int score, int index) {
    }
}

package com.campus.bounty.assistant;

import com.campus.bounty.assistant.dto.AssistantCard;
import com.campus.bounty.assistant.dto.AssistantChatReq;
import com.campus.bounty.assistant.dto.AssistantChatResp;
import com.campus.bounty.assistant.dto.AssistantLink;
import com.campus.bounty.assistant.dto.AssistantStatusView;
import com.campus.bounty.common.BizException;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * 助手的编排层：校验 → 配额 → 拦截代操作 → 预取 → 拼 Prompt → 调模型 → 出卡片。
 *
 * <p>刻意<b>不加</b> {@code @Transactional}：整条链路全是只读操作，加了事务只会：
 * ① 让共享库的两个连接被一次问答长期占住；② 把「上游超时 45 秒」变成「数据库事务挂 45 秒」。
 *
 * <p>也没有任何写接口调用。助手在物理上不具备下单、支付、退款的能力，
 * 提示词与话术拦截只是第二道、第三道防线。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AssistantService {
    static final String UNAVAILABLE = "智能助手当前未启用，请稍后再试。";

    private final AssistantProperties properties;
    private final AssistantKnowledgeBase knowledgeBase;
    private final AssistantQuotaService quotaService;
    private final AssistantIntentGuard intentGuard;
    private final AssistantContextPlanner contextPlanner;
    private final AssistantContextService contextService;
    private final AssistantPromptBuilder promptBuilder;
    private final AssistantCardFactory cardFactory;
    private final AssistantPageRouter pageRouter;
    private final LlmClient llmClient;

    @PostConstruct
    void reportAvailability() {
        if (!properties.isEnabled()) {
            log.info("智能助手未启用（app.assistant.enabled=false），前端不会显示入口");
            return;
        }
        if (!properties.hasApiKey()) {
            log.warn("智能助手已启用但未配置 ASSISTANT_API_KEY，助手将不可用");
        }
        if (!knowledgeBase.loaded()) {
            log.warn("智能助手知识库为空，助手将不可用");
        }
        if (available()) {
            log.info("智能助手就绪：model={} baseUrl={} 知识库 {} 个文件 每日配额 {}",
                    properties.safeModel(), properties.normalizedBaseUrl(),
                    knowledgeBase.fileCount(), quotaService.dailyLimit());
        }
    }

    public boolean available() {
        return properties.isEnabled() && properties.hasApiKey() && knowledgeBase.loaded();
    }

    public AssistantStatusView status(Long userId) {
        return new AssistantStatusView(properties.isEnabled(), available(),
                quotaService.dailyLimit(), quotaService.remainingToday(userId));
    }

    public AssistantChatResp chat(Long userId, AssistantChatReq request) {
        if (!properties.isEnabled()) {
            throw new BizException(50300, UNAVAILABLE);
        }
        if (!available()) {
            throw new BizException(50300, "智能助手暂时不可用，请稍后再试。");
        }
        String message = requireMessage(request);
        List<AssistantChatReq.History> history = request.history();
        String page = safePage(request.page());

        String blocked = intentGuard.blockedAnswer(message);
        if (blocked != null) {
            // 不消耗配额：用户被拒绝了一次，不该再被扣一次机会
            return new AssistantChatResp(blocked, pageRouter.links(message, page, history),
                    List.of(), List.of(), quotaService.remainingToday(userId), quotaService.dailyLimit());
        }

        quotaService.acquire(userId);
        long started = System.currentTimeMillis();
        try {
            AssistantContextPlanner.Plan plan = contextPlanner.plan(message, page, history);
            AssistantContextResult context = loadContext(userId, plan);
            List<LlmMessage> messages = promptBuilder.build(context, history, message);
            String answer = clampAnswer(llmClient.complete(messages));
            List<AssistantCard> cards = cardFactory.build(context.snapshot());
            List<AssistantLink> links = pageRouter.links(message, page, history);

            quotaService.consume(userId);
            log.info("assistant chat userId={} modules={} cards={} warnings={} cost={}ms",
                    userId, plan.modules(), cards.size(), context.warnings().size(),
                    System.currentTimeMillis() - started);
            return new AssistantChatResp(answer, links, cards, context.warnings(),
                    quotaService.remainingToday(userId), quotaService.dailyLimit());
        } catch (LlmException e) {
            // 上游失败不扣配额：让用户点一次「重试」就烧掉一次额度，是最容易被投诉的设计
            throw new BizException(e.getCode(), e.getMessage());
        } finally {
            quotaService.release(userId);
        }
    }

    /** 预取本身出问题（不是单模块失败）时，退化成纯规则答疑，不让整次提问失败 */
    private AssistantContextResult loadContext(Long userId, AssistantContextPlanner.Plan plan) {
        if (!properties.isContextEnabled() || plan.isEmpty()) {
            return AssistantContextResult.none(plan.dropped());
        }
        try {
            return contextService.load(userId, plan);
        } catch (RuntimeException e) {
            log.warn("助手预取整体失败 userId={} error={}", userId, e.getClass().getSimpleName());
            return AssistantContextResult.none(plan.dropped());
        }
    }

    private String requireMessage(AssistantChatReq request) {
        String raw = request == null || request.message() == null ? "" : request.message();
        int max = Math.max(1, properties.getMaxMessageChars());
        if (raw.isBlank()) {
            throw new BizException(40000, "请先输入你的问题。");
        }
        if (raw.strip().length() > max) {
            throw new BizException(40000, "问题太长了，请控制在 " + max + " 字以内。");
        }
        String cleaned = AssistantLabels.clean(raw, max);
        if (cleaned == null) {
            throw new BizException(40000, "请先输入你的问题。");
        }
        return cleaned;
    }

    /** 页面名只是上下文提示，非法值直接忽略，不报错——用户不该因为一个内部字段被挡住 */
    private String safePage(String page) {
        return pageRouter.isSafePage(page) ? page : null;
    }

    private String clampAnswer(String answer) {
        String text = AssistantLabels.plainText(answer);
        if (text.isEmpty()) {
            throw new LlmException(LlmException.CODE_UPSTREAM, "模型返回了空答案，请重试。");
        }
        return AssistantLabels.truncate(text, Math.max(200, properties.getMaxAnswerChars()));
    }
}

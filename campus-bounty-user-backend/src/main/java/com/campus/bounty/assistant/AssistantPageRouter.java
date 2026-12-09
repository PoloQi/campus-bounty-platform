package com.campus.bounty.assistant;

import com.campus.bounty.assistant.dto.AssistantChatReq;
import com.campus.bounty.assistant.dto.AssistantLink;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 关键词 → 页面入口。
 *
 * <p>为什么不让模型直接给链接：模型给的 URL 不可信（幻觉路径、外链、钓鱼），
 * 而且改一次路由就要重训提示词。这里只维护一张白名单表，
 * 模型在正文里只提页面<b>名称</b>，真正的链接由后端生成、前端再校验一次。
 */
@Component
public class AssistantPageRouter {
    /** 页面名只允许小写字母开头的短标识，防止把任意字符串塞进路由 */
    private static final Pattern PAGE = Pattern.compile("^[a-z][a-z0-9-]{0,31}$");
    private static final Pattern ARG = Pattern.compile("^[a-zA-Z0-9_-]{1,32}$");

    /** 白名单：page → 给模型看的说明 */
    private static final Map<String, String> PAGES = new LinkedHashMap<>();

    static {
        PAGES.put("home", "首页");
        PAGES.put("bounties", "交易广场（悬赏与服务大厅）");
        PAGES.put("services", "技能服务列表");
        PAGES.put("publish-bounty", "发布悬赏");
        PAGES.put("publish-service", "挂牌服务");
        PAGES.put("trade", "交易帖详情（需要帖子 id）");
        PAGES.put("orders", "我的交易（参数 buyer / seller）");
        PAGES.put("order", "订单详情（需要订单 id）");
        PAGES.put("wallet", "我的钱包");
        PAGES.put("credit", "我的信用（口碑分、履约分、档位）");
        PAGES.put("takers", "悬赏达人榜");
        PAGES.put("invites", "收到的定向邀请");
        PAGES.put("provider", "服务者中心（申请开店、店铺与档期）");
        PAGES.put("store", "服务者店铺主页（需要用户 id）");
        PAGES.put("case", "争议案件详情（需要案件 id）");
        PAGES.put("jury", "评审小法庭");
        PAGES.put("community", "社区");
        PAGES.put("post", "社区帖详情（需要帖子 id）");
        PAGES.put("messages", "私信");
        PAGES.put("notifications", "消息中心");
        PAGES.put("subscriptions", "新单订阅");
        PAGES.put("reviews", "同学评价");
        PAGES.put("profile", "个人资料");
        PAGES.put("search", "全站搜索");
        PAGES.put("personal", "个人中心");
    }

    private record Rule(List<String> keywords, String label, String page, List<String> args) {
    }

    /** 按「用户最可能在找的入口」排序，命中即停，最多两条 */
    private static final List<Rule> RULES = List.of(
            new Rule(List.of("钱包", "余额", "流水", "冻结", "充值", "提现", "到账"),
                    "我的钱包", "wallet", List.of()),
            new Rule(List.of("退款", "售后", "协商", "到账"), "我的交易", "orders", List.of("buyer")),
            new Rule(List.of("争议", "小法庭", "申诉", "举证", "裁决", "追回"),
                    "评审小法庭", "jury", List.of("mine")),
            new Rule(List.of("信用", "口碑", "履约", "档位"), "我的信用", "credit", List.of()),
            new Rule(List.of("达人", "排行榜", "榜单"), "悬赏达人榜", "takers", List.of()),
            new Rule(List.of("开店", "店铺", "服务者", "挂牌", "档期", "封面"),
                    "服务者中心", "provider", List.of()),
            new Rule(List.of("发布", "悬赏怎么发", "发单"), "发布悬赏", "publish-bounty", List.of()),
            new Rule(List.of("订阅", "推送", "提醒"), "新单订阅", "subscriptions", List.of()),
            new Rule(List.of("社区", "发帖", "帖子", "评论"), "社区", "community", List.of()),
            new Rule(List.of("私信", "聊天", "沟通"), "私信", "messages", List.of()),
            new Rule(List.of("通知", "消息中心"), "消息中心", "notifications", List.of()),
            new Rule(List.of("评价", "追加", "回复评价"), "同学评价", "reviews", List.of()),
            new Rule(List.of("资料", "昵称", "头像", "密码"), "个人资料", "profile", List.of()),
            new Rule(List.of("搜索"), "全站搜索", "search", List.of()),
            new Rule(List.of("邀请", "定向"), "收到的邀请", "invites", List.of()));

    /** 给 Prompt 用的紧凑页面地图：只有名称与用途，不含 URL */
    public String pageMap() {
        StringBuilder builder = new StringBuilder();
        PAGES.forEach((name, label) -> {
            if (builder.length() > 0) {
                builder.append("；");
            }
            builder.append(label).append("（").append(name).append("）");
        });
        return builder.toString();
    }

    public Set<String> pageNames() {
        return PAGES.keySet();
    }

    public boolean isSafePage(String page) {
        return page != null && PAGE.matcher(page).matches() && PAGES.containsKey(page);
    }

    public boolean isSafeArg(String arg) {
        return arg != null && ARG.matcher(arg).matches();
    }

    /**
     * 生成页面入口。最多两条：一条「主入口」+ 一条「相关」，再多就成了导航菜单。
     */
    public List<AssistantLink> links(String message, String page, List<AssistantChatReq.History> history) {
        String text = message == null ? "" : message;
        if (!text.isEmpty() && text.length() < 8 && history != null && !history.isEmpty()
                && history.get(history.size() - 1) != null
                && "user".equals(history.get(history.size() - 1).role())) {
            // 追问很短时把上一句一起看，否则「那还差多少」一条规则都命中不了
            text = history.get(history.size() - 1).content() + " " + text;
        }
        List<AssistantLink> links = new ArrayList<>();
        for (Rule rule : RULES) {
            if (links.size() >= 2) {
                break;
            }
            if (!matches(text, rule)) {
                continue;
            }
            boolean duplicated = links.stream().anyMatch(link -> link.page().equals(rule.page()));
            if (!duplicated) {
                links.add(new AssistantLink(rule.label(), rule.page(), rule.args()));
            }
        }
        if (links.isEmpty() && isSafePage(page)) {
            // 什么都没命中时给「当前页」一个回退入口，至少不会一句话说完就没处去
            links.add(new AssistantLink(PAGES.get(page), page, List.of()));
        }
        return List.copyOf(links);
    }

    private boolean matches(String text, Rule rule) {
        for (String keyword : rule.keywords()) {
            if (text.contains(keyword)) {
                return true;
            }
        }
        return false;
    }
}

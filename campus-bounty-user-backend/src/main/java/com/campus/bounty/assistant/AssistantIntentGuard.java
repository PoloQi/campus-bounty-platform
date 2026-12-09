package com.campus.bounty.assistant;

import org.springframework.stereotype.Component;

import java.util.regex.Pattern;

/**
 * 代操作话术拦截。
 *
 * <p>助手物理上没有写接口，所以「被模型骗着下了单」不会发生。但还有另一类风险：
 * 用户说「帮我申请退款」，模型若回答「好的，已为你提交」，用户就会以为事情办完了，
 * 然后在 24 小时答复期里干等。这条拦截就是为了堵住这种「承诺已代办」的错觉。
 *
 * <p>判定只看两个条件同时成立：<b>请求句式</b>（帮我 / 替我 / 给我…）
 * 紧接着是<b>写操作动作</b>（下单、支付、退款、申诉…）。
 * 「帮我看看退款进度」中间隔了「看看」，属于查看请求，必须放行。
 */
@Component
public class AssistantIntentGuard {
    /** 委托句式；中间允许少量修饰词，但不允许「看/查/问/说」这类查看动作 */
    private static final Pattern REQUEST = Pattern.compile(
            "(帮我|替我|帮忙|代我|给我|你帮我|你替我|麻烦你|能不能帮|可以帮|能否帮)"
                    + "((?:(?![看查问说讲]).){0,4}?)"
                    + "(下单|支付|付款|充值|发布|接单|交付|确认收货|确认完成|取消订单|取消|申请退款|发起退款|申请售后|退款|申诉|举证|投票|评价|举报|提现|追回)");

    private static final String ANSWER = "这件事我不能替你做，也不该假装做了。"
            + "下单、支付、退款、申诉这些动作都需要你本人在页面上完成，我只有查看和解释的权限。"
            + "如果你只是想确认流程或看进度，可以直接问我，我可以把该走的步骤和入口说清楚。";

    /**
     * @return 命中时返回固定的拒绝文案；未命中返回 {@code null}
     */
    public String blockedAnswer(String message) {
        if (message == null || message.isBlank()) {
            return null;
        }
        return REQUEST.matcher(message).find() ? ANSWER : null;
    }

    public boolean isWriteRequest(String message) {
        return blockedAnswer(message) != null;
    }
}

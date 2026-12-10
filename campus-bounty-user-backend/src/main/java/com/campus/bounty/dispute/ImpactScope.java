package com.campus.bounty.dispute;

import java.util.List;

/**
 * 客观影响范围：问题「影响到什么」，而不是「有多严重」。
 *
 * <p>它替代了原来那个跨场景的五档刻度。区别在于这里每一档都对应一件可观察的事：
 * 整单没拿到服务、只有部分时段受影响、只有部分交付物有问题、东西根本不能用、另外还赔了钱。
 * 用户不需要先在脑子里排一个「轻微→全部损失」的序，只需要回答「哪些东西受到了影响」。
 *
 * <p>{@link #ANY} 只作规则表的通配值，不暴露给用户，也不会写进案件/协商单。
 */
public enum ImpactScope {
    /** 整单都没拿到约定的服务 */
    WHOLE_ORDER,
    /** 只有部分时段/部分期限受影响（迟到、中途停摆） */
    PARTIAL_TIME,
    /** 只有部分交付物/部分条目有问题 */
    PARTIAL_ITEM,
    /** 交付物完全不可用 */
    UNUSABLE,
    /** 除了订单金额，还产生了额外损失（物品损坏、二次收费） */
    EXTRA_LOSS,
    /** 规则行的通配值，不是用户可选项 */
    ANY;

    /** 用户可选项：不含规则通配值 */
    public static List<ImpactScope> userSelectable() {
        return List.of(WHOLE_ORDER, PARTIAL_TIME, PARTIAL_ITEM, UNUSABLE, EXTRA_LOSS);
    }
}

package com.campus.bounty.dispute;

/**
 * 争议类型。
 *
 * <p>三种入口对应三个不同的事实：
 * <ul>
 *   <li>{@link #APPEAL}：交易还在途中（托管未动），判完再决定钱怎么分；</li>
 *   <li>{@link #AFTER_SALE}：交易已完结、钱已放给卖家，只能从卖家余额追回；</li>
 *   <li>{@link #RECLAIM}：退款已经执行、钱已到买家手上，卖家不服，要从买家余额追回。</li>
 * </ul>
 * 三者的钱在不同口袋里，所以必须分开立类型——混成一类迟早出现「从冻结款里退一笔
 * 早已解冻的钱」这种账。
 */
public enum CaseType {
    APPEAL,
    AFTER_SALE,
    /** 卖家申诉：系统自动退款或协商退款已执行，卖家认为不该退，向平台申请追回 */
    RECLAIM
}

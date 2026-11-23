package com.campus.bounty.trade;

/**
 * 交付方式。线下交付意味着"钱和货在同一时刻交换"，
 * 所以必须有一个只有双方当场才知道的核销码，否则"点确认"只是一句口头承诺。
 */
public enum DeliveryMode {
    /** 线上交付：文件、代码、文档等，买家核对后直接确认 */
    ONLINE,
    /** 线下交付：代取快递、跑腿、占座等，买家当面输码结算 */
    OFFLINE
}

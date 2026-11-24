package com.campus.bounty.dispute;

/**
 * 争议事由。S5 的判责规则表用 reason_code × damage_level × party_role 三元组给出默认比例，
 * 所以这里必须是受控枚举而不是自由文本——自由文本没法查表，只能靠人拍脑袋。
 */
public enum ReasonCode {
    /** 未按约定时间交付 */
    NOT_DELIVERED,
    /** 交付内容与描述不符 */
    MISMATCH,
    /** 质量问题 */
    QUALITY,
    /** 引导私下交易 */
    OFF_PLATFORM,
    /** 超时交付（S5 判责刻度用） */
    LATE,
    /** 物品损坏或丢失 */
    DAMAGE,
    /** 爽约未到场 */
    NO_SHOW,
    /** 恶意申诉 */
    ABUSE,
    /** 其他 */
    OTHER
}

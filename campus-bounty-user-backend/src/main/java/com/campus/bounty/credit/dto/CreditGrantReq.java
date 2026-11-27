package com.campus.bounty.credit.dto;

import lombok.Data;

/**
 * 授予培训/志愿加分。
 *
 * <p>只有事由，没有任何金额字段——测试会反射断言这一点，
 * 因为「能传钱」本身就是合规事故，而不是可扩展性。
 */
@Data
public class CreditGrantReq {
    /** TRAINING（默认）或 VOLUNTEER，二者只是备注口径不同，加分数值一致 */
    private String type;
    private String note;
}

package com.campus.bounty.review.dto;

import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.util.List;

/**
 * 结构化评价提交体。
 *
 * <p>范围与「子分同空同填」这类规则不在这里用注解表达，而是放在服务层：
 * 前端会直接调服务层复用同一套校验，注解只在走 HTTP 时才生效。
 */
@Data
public class ReviewSubmitReq {
    @NotNull(message = "订单ID不能为空")
    private Long orderId;

    /** 综合星级 1-5，必填 */
    private Integer score;

    /** 三项子分：要么全填，要么全空。半填说明用户没理解表单，拒绝比默默补均值诚实 */
    private Integer scoreQuality;
    private Integer scoreSpeed;
    private Integer scoreAttitude;

    private List<String> tags;
    private List<String> images;

    /** 允许为空：纯打星是真实存在的行为 */
    private String content;
}

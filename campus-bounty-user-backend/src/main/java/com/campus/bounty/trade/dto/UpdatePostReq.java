package com.campus.bounty.trade.dto;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 发布者修改交易帖。悬赏的 {@code deadline} 必填且必须晚于当前时间，
 * 服务没有截止时间；这项区分由 service 层按帖子类型校验，
 * 无法用 Bean Validation 的通用注解表达。
 */
@Data
public class UpdatePostReq {
    @NotBlank(message = "标题不能为空")
    @Size(max = 80, message = "标题最多 80 字")
    private String title;

    @NotBlank(message = "描述不能为空")
    @Size(max = 1000, message = "描述最多 1000 字")
    private String description;

    @Size(max = 500, message = "图片信息最多 500 字")
    private String images;

    @NotNull(message = "金额不能为空")
    @DecimalMin(value = "0.00", inclusive = false, message = "金额必须大于 0")
    @Digits(integer = 8, fraction = 2, message = "金额最多两位小数")
    private BigDecimal price;

    @NotBlank(message = "分类不能为空")
    @Size(max = 30, message = "分类最多 30 字")
    private String category;

    @Size(max = 100, message = "交接地址最多 100 字")
    private String address;

    private LocalDateTime deadline;

    /** 服务成交方式。null 表示保持原值——老客户端编辑时不该把计费方式重置 */
    private com.campus.bounty.trade.ServiceBillingMode billingMode;
}
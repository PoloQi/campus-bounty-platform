package com.campus.bounty.dispute.dto;

import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 陪审任务视图。注意这里没有任何票数字段——盲投不是前端隐藏，
 * 而是接口根本不下发。想串通也无从知道别人投了没有。
 */
@Data
public class JuryTaskView {
    private Long taskId;
    private Long caseId;
    private String reasonCode;
    private String reason;
    private BigDecimal amount;
    private String buyerLabel;
    private String sellerLabel;
    private LocalDateTime expireAt;
    private boolean voted;
}

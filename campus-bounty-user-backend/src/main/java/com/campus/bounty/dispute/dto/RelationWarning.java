package com.campus.bounty.dispute.dto;

import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/**
 * 关联预警：只报"哪张陪审任务有问题、因为什么"，不报是谁。
 * 管理员需要的是决定要不要作废这一票，不是知道这位同学叫什么。
 */
@Data
public class RelationWarning {
    private List<Flag> flags = new ArrayList<>();
    private String summary;

    @Data
    public static class Flag {
        private Long taskId;
        /** TRADE_HISTORY / FREQUENT_CHAT */
        private String reason;
    }
}

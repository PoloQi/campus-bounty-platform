package com.campus.bounty.credit.dto;

import com.campus.bounty.credit.CreditEvent;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/** 本人可见的一条信用事件。不含来源单据的内部 id，避免把治理链其余对象暴露出去 */
@Data
public class CreditEventRow {
    private String track;
    private String eventType;
    private BigDecimal delta;
    private BigDecimal scoreAfter;
    private String note;
    private LocalDateTime createdAt;

    public static CreditEventRow of(CreditEvent event) {
        CreditEventRow row = new CreditEventRow();
        row.track = event.getTrack();
        row.eventType = event.getEventType();
        row.delta = event.getDelta();
        row.scoreAfter = event.getScoreAfter();
        row.note = event.getNote();
        row.createdAt = event.getCreatedAt();
        return row;
    }
}

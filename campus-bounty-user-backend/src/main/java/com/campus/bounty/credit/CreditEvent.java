package com.campus.bounty.credit;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 信用事件流水，<b>只增不删不改</b>。
 *
 * <p>存在的全部理由是「可回溯」：任何一次加减分都要能回答是谁、因为哪张单据、
 * 什么时候改的。快照表只有当前值，答不了这些问题。
 *
 * <p>{@code delta} 记的是<b>实际生效</b>的增量，不是申请值——履约分上下限会把
 * 申请值夹掉一部分，只有夹完的值进流水，才能保住
 * {@code 12 + Σ(delta) == fulfil_points} 这条账本恒等式（改判冲正也走得通）。
 */
@Entity
@Table(name = "t_credit_event")
@Getter
@Setter
public class CreditEvent {
    public static final String TRACK_REPUTE = "REPUTE";
    public static final String TRACK_FULFIL = "FULFIL";
    /** 评审事实：delta 恒为 0，只记「他评过审、是否投中终局」，不改任何分数 */
    public static final String TRACK_JURY = "JURY";

    public static final String EVENT_REVIEW = "REVIEW";
    public static final String EVENT_ON_TIME = "ON_TIME";
    public static final String EVENT_EARLY = "EARLY";
    public static final String EVENT_LIABLE = "LIABLE";
    public static final String EVENT_TRAINING = "TRAINING";
    public static final String EVENT_JURY = "JURY";
    public static final String EVENT_JURY_AGREE = "JURY_AGREE";
    public static final String EVENT_RESET = "RESET";
    public static final String EVENT_REVERSAL = "REVERSAL";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Column(nullable = false, length = 16)
    private String track;

    @Column(name = "event_type", nullable = false, length = 32)
    private String eventType;

    /** 实际生效增量（clamp 之后），不是申请值 */
    @Column(nullable = false, precision = 6, scale = 2)
    private BigDecimal delta;

    @Column(name = "score_after", nullable = false, precision = 6, scale = 2)
    private BigDecimal scoreAfter;

    @Column(name = "ref_type", length = 16)
    private String refType;

    /** 与 refType + eventType 一起构成幂等键：同一张处罚单不能被折算两次 */
    @Column(name = "ref_id")
    private Long refId;

    @Column(length = 200)
    private String note;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt = LocalDateTime.now();
}

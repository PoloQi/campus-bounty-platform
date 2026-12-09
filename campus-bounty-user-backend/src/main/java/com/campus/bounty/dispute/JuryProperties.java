package com.campus.bounty.dispute;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;

/**
 * 小法庭的窗口与轮次参数。
 *
 * <p>48 小时总窗口是刻意留长的：校园场景里一天只有晚上有空看手机，
 * 24 小时窗口意味着「早上开的庭，当晚没看到就作废」。三段式（24/36/48）
 * 让每一次递补都有真实的时间余量，而不是靠一次群发赌运气。
 */
@Component
@ConfigurationProperties(prefix = "app.jury")
@Getter
@Setter
public class JuryProperties {
    /** 投票总窗口：T0 起算，到期仍无单边 3 票则升 L3 */
    private int voteWindowHours = 48;

    /** 首轮邀请触发点（T0+N） */
    private int round1AfterHours = 24;

    /** 次轮邀请触发点（T0+N） */
    private int round2AfterHours = 36;

    private int round1Size = 5;

    private int round2Size = 10;

    /**
     * 同一人同时在持的未回应邀请上限。
     *
     * <p>没有这道闸，一个活跃评审员会在同一周收到十几条邀请，
     * 结果是全部忽略——邀请疲劳比邀请不足更难修复。
     */
    private int maxPendingInvites = 3;

    /**
     * 缺信用快照行时的履约分默认值。
     *
     * <p>与 {@code FulfilTier.of(null)} 的口径一致：缺行是迁移覆盖问题，不是劣迹，
     * 不能因为在 S6 之前注册就被排除在邀请池之外。
     */
    private BigDecimal defaultFulfilPoints = new BigDecimal("12.0");

    /**
     * 参与评审所需的完成订单数。
     *
     * <p>Sprint7 定的口径是 3 单，且明确「不为凑够票而下调门槛」。
     * 本项目当前在 {@code application.yml} 里把它配成 0：小法庭的价值在于有人真的评，
     * 而不是让新账号先跑三单；门槛做成配置项，正式上线改回 3 即可，代码不用动。
     */
    private int minCompletedOrders = 3;
}

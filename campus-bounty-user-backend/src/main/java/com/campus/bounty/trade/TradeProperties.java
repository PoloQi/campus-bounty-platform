package com.campus.bounty.trade;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 交易时限参数。默认值写在代码里，application.yml 不配也能跑；
 * 验收时把 auto-confirm-hours 调成 0 就能立刻验证超时自动结算。
 */
@Component
@ConfigurationProperties(prefix = "app.trade")
@Getter
@Setter
public class TradeProperties {
    /** 交付后多少小时无人确认则自动放款，沉默视为同意 */
    private int autoConfirmHours = 72;

    /** 自动放款前多少小时提醒买家，必须小于 autoConfirmHours 才生效 */
    private int confirmRemindBeforeHours = 6;

    /**
     * 每人每日定向邀请配额。
     *
     * <p>配额的口径是「当日已创建邀请数」，包含被拒绝、过期、撤回的那些——
     * 只算成功的话，发布者可以靠「邀请—被拒—再邀请」无限骚扰同一个人。
     */
    private int inviteDailyQuota = 5;

    /** 邀请过期扫描间隔 */
    private long inviteExpiryScanMs = 60000;
}

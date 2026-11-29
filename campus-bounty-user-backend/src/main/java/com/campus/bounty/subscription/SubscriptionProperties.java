package com.campus.bounty.subscription;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 订阅推送参数。
 *
 * <p>上限是产品约束而不是性能约束：一个「跑腿」订阅在开学季一天能命中几十条，
 * 逐条推送的结果是用户关掉通知，而不是多接几单。
 */
@Component
@ConfigurationProperties(prefix = "app.subscription")
@Getter
@Setter
public class SubscriptionProperties {
    /** 每日单条推送上限，超出后合并为一条汇总 */
    private int dailyPushCap = 5;

    /** 每人最多保存多少条订阅 */
    private int maxPerUser = 10;
}

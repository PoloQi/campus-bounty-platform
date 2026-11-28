package com.campus.bounty.wallet;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;

/**
 * 充值风控参数。默认值写在代码里，application.yml 里不配也能跑；
 * 想调限额时只需加 app.wallet.* 三个键，不必改代码。
 */
@Component
@ConfigurationProperties(prefix = "app.wallet")
@Getter
@Setter
public class WalletProperties {
    /** 单笔充值上限，校园场景不需要大额充值 */
    private BigDecimal rechargeSingleLimit = new BigDecimal("500.00");

    /** 单日累计充值上限 */
    private BigDecimal rechargeDailyLimit = new BigDecimal("2000.00");

    /** 支付单有效期（分钟），超时自动关单 */
    private int paymentExpireMinutes = 30;
}

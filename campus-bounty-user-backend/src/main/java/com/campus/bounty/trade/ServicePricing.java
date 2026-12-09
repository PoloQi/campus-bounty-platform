package com.campus.bounty.trade;

import com.campus.bounty.common.BizException;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.LocalDateTime;

/**
 * 服务金额计算的唯一入口。
 *
 * <p>按时长计价的公式会同时出现在「排档期时的上限预检」和「下单时的实际扣款」两处。
 * 两处各写一遍，迟早出现「排档期时算 60 元能过、下单时算 61 元超限」这种自相矛盾的页面。
 */
public final class ServicePricing {
    private static final BigDecimal SECONDS_PER_HOUR = BigDecimal.valueOf(3600);

    /**
     * 一单最多几件。与前端 {@code MAX_ITEM_COUNT} 保持一致。
     *
     * <p>按件计价本身不限件数——「拿几个快递」由买家说了算。这个上限只挡明显的误输入：
     * 金额是乘出来的，一个手滑填成 99999 就会变成一笔远超履约额度的订单。
     * 真实业务（几十杯奶茶、一推车快递）都还远在这个数字之内。
     */
    public static final int MAX_ITEM_COUNT = 999;

    private ServicePricing() {
    }

    /**
     * 按档期时长计算的订单金额：每小时单价 × 小时数，四舍五入到分。
     *
     * @throws BizException 单价缺失或档期时长不为正
     */
    public static BigDecimal hourlyAmount(BigDecimal unitPrice, LocalDateTime start, LocalDateTime end) {
        if (unitPrice == null) {
            throw new BizException("服务的每小时单价未设置");
        }
        if (start == null || end == null) {
            throw new BizException("档期缺少起止时间");
        }
        long seconds = Duration.between(start, end).getSeconds();
        if (seconds <= 0) {
            throw new BizException("档期时长必须大于 0");
        }
        return unitPrice.multiply(BigDecimal.valueOf(seconds))
                .divide(SECONDS_PER_HOUR, 2, RoundingMode.HALF_UP);
    }

    /**
     * 按件计价的订单金额：每件单价 × 件数，四舍五入到分。
     *
     * @throws BizException 单价缺失或件数不为正
     */
    public static BigDecimal perItemAmount(BigDecimal unitPrice, int count) {
        if (unitPrice == null) {
            throw new BizException("服务的每件单价未设置");
        }
        if (count < 1) {
            throw new BizException("件数至少为 1 件");
        }
        return unitPrice.multiply(BigDecimal.valueOf(count)).setScale(2, RoundingMode.HALF_UP);
    }

    /**
     * 校验买家填的件数。
     *
     * <p>{@code null} 落成 1 件：老客户端不认这个字段，缺省必须是「买一件」，
     * 而不是 0 元订单或直接失败。其余越界一律拒绝——金额是乘出来的，
     * 这里静默修正会让扣款金额与买家填的数字对不上。
     */
    public static int requireItemCount(Integer requested) {
        if (requested == null) {
            return 1;
        }
        if (requested < 1) {
            throw new BizException("件数至少为 1 件");
        }
        if (requested > MAX_ITEM_COUNT) {
            throw new BizException("件数最多 " + MAX_ITEM_COUNT + " 件，请分开下单");
        }
        return requested;
    }
}
package com.campus.bounty.wallet;

import com.campus.bounty.common.BizException;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 充值支付单服务。
 *
 * <p>三条硬规则：
 * <ol>
 *   <li>余额只能由 PAID 支付单驱动，业务代码不再直接加钱；</li>
 *   <li>同一回调重复投递只入账一次（状态机 + 支付单行锁）；</li>
 *   <li>单笔与单日都有上限，超限在创建阶段就拒绝，不产生任何流水。</li>
 * </ol>
 */
@Service
@RequiredArgsConstructor
public class PaymentService {
    private static final DateTimeFormatter ORDER_NO_TIME = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");
    private static final String MOCK_TXN_PREFIX = "MOCK-";

    private final PaymentOrderRepository paymentOrderRepository;
    private final WalletService walletService;
    private final WalletProperties properties;

    /**
     * 创建充值单。相同幂等键重复提交返回同一张单，不会产生第二张。
     */
    @Transactional
    public PaymentOrder createRecharge(Long userId, BigDecimal amount, String idempotencyKey) {
        String key = normalizeKey(idempotencyKey);
        validateAmount(amount);

        var existing = paymentOrderRepository.findByUserIdAndIdempotencyKey(userId, key);
        if (existing.isPresent()) {
            return existing.get();
        }
        validateDailyLimit(userId, amount);

        PaymentOrder order = new PaymentOrder();
        order.setOrderNo(nextOrderNo());
        order.setUserId(userId);
        order.setAmount(amount);
        order.setChannel(PaymentChannel.MOCK);
        order.setStatus(PaymentStatus.CREATED);
        order.setIdempotencyKey(key);
        order.setExpireAt(LocalDateTime.now().plusMinutes(properties.getPaymentExpireMinutes()));
        try {
            return paymentOrderRepository.saveAndFlush(order);
        } catch (DataIntegrityViolationException e) {
            // 幂等键或单号并发冲突。事务已不可继续，直接让调用方重试。
            throw new BizException("充值单创建冲突，请稍后重试");
        }
    }

    /**
     * 一键充值：创建支付单并立即模拟支付成功。
     *
     * <p>保留这个入口是为了兼容既有前端（它是"点一下就充好"的交互），
     * 但底层已经换成"建单 → 回调 → 入账"三步，不再有绕过单据的加钱路径。
     */
    @Transactional
    public Wallet rechargeNow(Long userId, BigDecimal amount, String idempotencyKey) {
        PaymentOrder order = createRecharge(userId, amount, idempotencyKey);
        if (order.getStatus() == PaymentStatus.CREATED) {
            callback(order.getOrderNo(), MOCK_TXN_PREFIX + order.getOrderNo(), order.getAmount());
        } else if (order.getStatus() != PaymentStatus.PAID) {
            throw new BizException("该充值请求已关闭，请重新发起");
        }
        return walletService.getOrCreate(userId);
    }

    /**
     * 支付回调。重复投递返回原单，余额不会二次增加——这是 AC-S4-01 的实现点。
     */
    @Transactional
    public PaymentOrder callback(String orderNo, String channelTxnId, BigDecimal paidAmount) {
        PaymentOrder order = paymentOrderRepository.lockByOrderNo(orderNo)
                .orElseThrow(() -> new BizException("支付单不存在"));
        if (order.getStatus() == PaymentStatus.PAID) {
            return order;
        }
        if (order.getStatus() != PaymentStatus.CREATED) {
            throw new BizException("支付单状态不允许支付：" + order.getStatus());
        }
        if (order.getExpireAt() != null && !order.getExpireAt().isAfter(LocalDateTime.now())) {
            // 不在这里改状态：事务会因异常回滚，关单交给定时任务统一处理。
            throw new BizException("支付单已过期，请重新发起充值");
        }
        if (paidAmount != null && paidAmount.compareTo(order.getAmount()) != 0) {
            throw new BizException("回调金额与支付单不一致");
        }

        order.setChannelTxnId(channelTxnId);
        order.setStatus(PaymentStatus.PAID);
        order.setPaidAt(LocalDateTime.now());
        order.setUpdatedAt(LocalDateTime.now());
        try {
            paymentOrderRepository.saveAndFlush(order);
        } catch (DataIntegrityViolationException e) {
            throw new BizException("该渠道流水号已被使用，疑似重复回调");
        }
        walletService.creditRecharge(order.getUserId(), order.getAmount(), order.getId());
        return order;
    }

    public List<PaymentOrder> listMine(Long userId) {
        return paymentOrderRepository.findByUserIdOrderByIdDesc(userId);
    }

    public PaymentOrder view(Long userId, String orderNo) {
        PaymentOrder order = paymentOrderRepository.findByOrderNo(orderNo)
                .orElseThrow(() -> new BizException("支付单不存在"));
        if (!userId.equals(order.getUserId())) {
            throw new BizException("无权查看该支付单");
        }
        return order;
    }

    /**
     * 关单任务：只处理 CREATED 且已过期的单。PAID 是终态，永不回退。
     */
    @Transactional
    public int closeExpired() {
        List<PaymentOrder> expired = paymentOrderRepository
                .findByStatusAndExpireAtBefore(PaymentStatus.CREATED, LocalDateTime.now());
        LocalDateTime now = LocalDateTime.now();
        for (PaymentOrder order : expired) {
            order.setStatus(PaymentStatus.CLOSED);
            order.setUpdatedAt(now);
        }
        paymentOrderRepository.saveAll(expired);
        return expired.size();
    }

    private String normalizeKey(String idempotencyKey) {
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            return UUID.randomUUID().toString();
        }
        String key = idempotencyKey.trim();
        if (key.length() > 36) {
            throw new BizException("幂等键长度不能超过 36 个字符");
        }
        return key;
    }

    private void validateAmount(BigDecimal amount) {
        if (amount == null || amount.signum() <= 0 || amount.stripTrailingZeros().scale() > 2) {
            throw new BizException("充值金额必须大于 0 且最多两位小数");
        }
        if (amount.compareTo(properties.getRechargeSingleLimit()) > 0) {
            throw new BizException("单笔充值不能超过 ¥" + properties.getRechargeSingleLimit().toPlainString());
        }
    }

    private void validateDailyLimit(Long userId, BigDecimal amount) {
        BigDecimal paidToday = paymentOrderRepository.sumPaidSince(userId, PaymentStatus.PAID,
                LocalDate.now().atStartOfDay());
        if (paidToday.add(amount).compareTo(properties.getRechargeDailyLimit()) > 0) {
            throw new BizException("超出单日充值上限 ¥" + properties.getRechargeDailyLimit().toPlainString()
                    + "，今日已充 ¥" + paidToday.toPlainString());
        }
    }

    private String nextOrderNo() {
        return "R" + ORDER_NO_TIME.format(LocalDateTime.now())
                + String.format("%06d", ThreadLocalRandom.current().nextInt(1_000_000));
    }
}

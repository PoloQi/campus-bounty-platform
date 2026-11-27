package com.campus.bounty.trade;

import com.campus.bounty.common.BizException;
import com.campus.bounty.credit.CreditProperties;
import com.campus.bounty.credit.FulfilService;
import com.campus.bounty.credit.FulfilService.Entitlement;
import com.campus.bounty.credit.FulfilTier;
import com.campus.bounty.notification.NotificationService;
import com.campus.bounty.review.ReviewService;
import com.campus.bounty.trade.dto.DeliverReq;
import com.campus.bounty.trade.dto.DeliveryView;
import com.campus.bounty.trade.dto.OrderDetailView;
import com.campus.bounty.wallet.WalletService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class TradeOrderService {
    static final String BOUNTY_EXPIRED = "BOUNTY_EXPIRED";
    static final String CONFIRM_REMINDER = "ORDER_CONFIRM_REMINDER";
    static final String AUTO_CONFIRMED = "ORDER_AUTO_CONFIRMED";
    /** 进行中取消的违约金比例：守约方已经投入了时间，全退等于让违约零成本 */
    static final BigDecimal CANCEL_PENALTY_RATE = new BigDecimal("0.10");

    /** 售后窗口：完成当日起 7 天。校园交易里"用了两天才发现不对"很常见，一天太短 */
    static final int AFTER_SALE_DAYS = 7;

    private final TradeOrderRepository orderRepository;
    private final TradePostRepository postRepository;
    private final WalletService walletService;
    private final NotificationService notificationService;
    private final DeliveryService deliveryService;
    private final TradeProperties tradeProperties;
    private final CreditProperties creditProperties;
    private final FulfilService fulfilService;

    /** 两种拦截要说清是哪一种：并发单数满了与订单金额超限，用户的下一步动作完全不同 */
    private String rejectionReason(Entitlement entitlement, long active, BigDecimal amount) {
        FulfilTier tier = entitlement.tier();
        String points = entitlement.points() == null ? "12.0" : entitlement.points().toPlainString();
        if (active >= tier.concurrentOrders()) {
            return "当前履约分 " + points + " 分，同时最多接 " + tier.concurrentOrders()
                    + " 单（进行中 " + active + " 单）";
        }
        return "当前履约分 " + points + " 分，只能接不超过 "
                + tier.maxOrderAmount().toPlainString() + " 元的订单";
    }

    private TradeOrder locked(Long orderId) {
        return orderRepository.findByIdForUpdate(orderId)
                .orElseThrow(() -> new BizException("订单不存在"));
    }

    private void closePostIfBounty(TradePost post) {
        if (post.getType() == PostType.BOUNTY) {
            post.setStatus(PostStatus.CLOSED);
            postRepository.save(post);
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public TradeOrder buy(Long postId, Long buyerId) {
        return buy(postId, buyerId, UUID.randomUUID());
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public TradeOrder buy(Long postId, Long buyerId, UUID requestId) {
        TradePost post = postRepository.findByIdForUpdate(postId)
                .orElseThrow(() -> new BizException("服务不存在"));
        if (post.getType() != PostType.SERVICE) {
            throw new BizException("该帖子不是服务");
        }
        String purchaseRequestId = requestId.toString();
        // The post lock serializes purchase attempts. Read committed sees an order written by the previous holder.
        var existing = orderRepository.findByPostIdAndBuyerIdAndPurchaseRequestId(postId, buyerId, purchaseRequestId);
        if (existing.isPresent()) {
            return existing.get();
        }
        if (post.getStatus() != PostStatus.OPEN) {
            throw new BizException("服务已下架");
        }
        if (buyerId.equals(post.getPublisherId())) {
            throw new BizException("不能购买自己发布的服务");
        }

        TradeOrder order = new TradeOrder();
        order.setPostId(postId);
        order.setBuyerId(buyerId);
        order.setSellerId(post.getPublisherId());
        order.setPurchaseRequestId(purchaseRequestId);
        order.setAmount(post.getPrice());
        order.setStatus(OrderStatus.IN_PROGRESS);
        // 服务下单即刻开始计时：帖子的 deadline 是「可被下单的截止」，不是交付期限
        order.setDueAt(LocalDateTime.now().plusHours(creditProperties.getServiceDueHours()));
        orderRepository.save(order);

        walletService.freeze(buyerId, post.getPrice(), order.getId());
        notificationService.push(post.getPublisherId(), "ORDER_CREATED", "你的服务有新订单", order.getId());
        return order;
    }

    public OrderDetailView detailForParticipant(Long orderId, Long userId) {
        TradeOrder order = orderRepository.findById(orderId)
                .orElseThrow(() -> new BizException("订单不存在"));
        if (!userId.equals(order.getBuyerId()) && !userId.equals(order.getSellerId())) {
            throw new BizException("你不是该订单参与方");
        }
        TradePost post = postRepository.findById(order.getPostId())
                .orElseThrow(() -> new BizException("服务不存在"));
        Delivery delivery = deliveryService.latestOrNull(orderId);
        OrderDetailView view = new OrderDetailView(order, post,
                delivery == null ? null : DeliveryView.of(delivery, userId.equals(order.getSellerId())));
        view.setReviewDeadline(ReviewService.reviewDeadline(order));
        return view;
    }

    /** 凭证查看：卖家能看到核销码，买家看不到——码必须靠当面传递 */
    public DeliveryView deliveryView(Long orderId, Long userId) {
        TradeOrder order = orderRepository.findById(orderId)
                .orElseThrow(() -> new BizException("订单不存在"));
        if (!userId.equals(order.getBuyerId()) && !userId.equals(order.getSellerId())) {
            throw new BizException("你不是该订单参与方");
        }
        return DeliveryView.of(deliveryService.latest(orderId), userId.equals(order.getSellerId()));
    }

    @Transactional
    public TradeOrder accept(Long orderId, Long accepterId) {
        TradeOrder order = locked(orderId);
        if (order.getStatus() != OrderStatus.PENDING) {
            throw new BizException("订单状态不允许此操作");
        }
        if (order.getBuyerId().equals(accepterId)) {
            throw new BizException("不能接自己的悬赏");
        }
        TradePost post = lockedPost(order);
        if (!isPendingBounty(order, post)) {
            throw new BizException("悬赏当前不可接单");
        }
        if (hasElapsed(post, BountyDeadline.now())) {
            throw new BizException("接单截止时间已过，请等待发布者延长");
        }
        // 权益闸门放在所有状态校验之后、改状态之前：此时订单行已锁，不引入新锁顺序。
        // 并发下两个人可能同时通过计数——校园场景的并发量与 2 连接池下，
        // 为此再对 user 行加锁会让每次接单都串行，代价大于收益。
        Entitlement entitlement = fulfilService.entitlementOf(accepterId);
        long active = orderRepository.countActiveAsSeller(accepterId);
        if (!entitlement.tier().canAccept((int) active, order.getAmount())) {
            throw new BizException(rejectionReason(entitlement, active, order.getAmount()));
        }
        order.setSellerId(accepterId);
        order.setStatus(OrderStatus.IN_PROGRESS);
        order.setUpdatedAt(LocalDateTime.now());
        orderRepository.save(order);
        post.setStatus(PostStatus.LOCKED);
        postRepository.save(post);
        notificationService.push(order.getBuyerId(), "ORDER_ACCEPTED", "你的悬赏已被接单", order.getId());
        return order;
    }

    private TradePost lockedPost(TradeOrder order) {
        return postRepository.findByIdForUpdate(order.getPostId())
                .orElseThrow(() -> new BizException("悬赏不存在"));
    }

    private boolean isPendingBounty(TradeOrder order, TradePost post) {
        return order.getStatus() == OrderStatus.PENDING && order.getSellerId() == null
                && post.getType() == PostType.BOUNTY && post.getStatus() == PostStatus.OPEN;
    }

    private boolean hasElapsed(TradePost post, LocalDateTime now) {
        return post.getDeadline() != null && !post.getDeadline().isAfter(now);
    }

    @Transactional
    public TradeOrder extendDeadline(Long orderId, Long operatorId, LocalDateTime deadline) {
        TradeOrder order = locked(orderId);
        if (!order.getBuyerId().equals(operatorId)) {
            throw new BizException("只有发布者可延长接单截止时间");
        }
        TradePost post = lockedPost(order);
        LocalDateTime now = BountyDeadline.now();
        if (!isPendingBounty(order, post) || !hasElapsed(post, now)) {
            throw new BizException("仅到期且无人接单的悬赏可延长");
        }
        if (deadline == null || !deadline.isAfter(now)) {
            throw new BizException("新的接单截止时间必须晚于当前时间");
        }

        post.setDeadline(deadline);
        order.setUpdatedAt(LocalDateTime.now());
        return order;
    }

    @Transactional
    public void notifyDeadlineElapsed(Long orderId) {
        TradeOrder order = locked(orderId);
        TradePost post = lockedPost(order);
        LocalDateTime now = BountyDeadline.now();
        if (!isPendingBounty(order, post) || !hasElapsed(post, now)) {
            return;
        }

        // The order lock serializes the check and write across scanners and deadline extensions.
        if (notificationService.hasNotificationSince(order.getBuyerId(), BOUNTY_EXPIRED, orderId, post.getDeadline())) {
            return;
        }
        notificationService.push(order.getBuyerId(), BOUNTY_EXPIRED,
                "悬赏「" + post.getTitle() + "」已超过接单截止时间。请取消悬赏或延长截止时间。", orderId, now);
    }

    /**
     * 标记交付。凭证先落库，凭证不合格时整个事务回滚，订单仍停在 IN_PROGRESS，
     * 从而实现"无凭证不可交付"（AC-S4-04）。
     */
    @Transactional
    public TradeOrder deliver(Long orderId, Long operatorId, DeliverReq request) {
        TradeOrder order = locked(orderId);
        if (order.getStatus() != OrderStatus.IN_PROGRESS) {
            throw new BizException("订单状态不允许此操作");
        }
        if (!operatorId.equals(order.getSellerId())) {
            throw new BizException("只有接单者可标记交付");
        }
        Delivery delivery = deliveryService.create(order, request.mode(), request.note(),
                request.images(), request.files());

        order.setStatus(OrderStatus.CONFIRMING);
        order.setUpdatedAt(LocalDateTime.now());
        TradeOrder saved = orderRepository.save(order);

        String hint = delivery.isOffline()
                ? "对方已线下交付，请当面核对后输入核销码完成交易"
                : "对方已交付，请核对凭证后确认";
        notificationService.push(order.getBuyerId(), "ORDER_DELIVERED", hint, order.getId());
        if (delivery.isOffline()) {
            notificationService.push(order.getSellerId(), "DELIVERY_CODE_ISSUED",
                    "核销码 " + delivery.getVerifyCode() + " 已生成，请当面告知对方，切勿提前发送", order.getId());
        }
        return saved;
    }

    /** 线下核销：买家输对码即视为当面验收通过，钱当场结给卖家 */
    @Transactional
    public TradeOrder verifyCode(Long orderId, Long operatorId, String code) {
        TradeOrder order = locked(orderId);
        if (order.getStatus() != OrderStatus.CONFIRMING) {
            throw new BizException("订单状态不允许此操作");
        }
        if (!operatorId.equals(order.getBuyerId())) {
            throw new BizException("只有发布者可核销");
        }
        deliveryService.verify(orderId, code);
        completeEscrow(order, OrderStatus.COMPLETED);
        notificationService.push(order.getSellerId(), "ORDER_COMPLETED", "对方已核销，赏金已到账", order.getId());
        return order;
    }

    @Transactional
    public TradeOrder confirm(Long orderId, Long operatorId) {
        TradeOrder order = locked(orderId);
        if (order.getStatus() != OrderStatus.CONFIRMING) {
            throw new BizException("订单状态不允许此操作");
        }
        if (!operatorId.equals(order.getBuyerId())) {
            throw new BizException("只有发布者可确认完成");
        }
        Delivery delivery = deliveryService.latest(orderId);
        if (delivery.isOffline() && !delivery.isVerified()) {
            throw new BizException("线下交付请当面核对后输入核销码完成交易");
        }
        completeEscrow(order, OrderStatus.COMPLETED);
        notificationService.push(order.getSellerId(), "ORDER_COMPLETED", "订单已完成，赏金已到账", order.getId());
        return order;
    }

    /**
     * 沉默视为同意：交付满 auto-confirm-hours 无人操作，系统自动放款。
     * 买家已经把货拿到手却拖着不点确认，是校园场景里最常见的"软赖账"，
     * 不给卖家一条自动到账的路，钱就会一直冻在托管里。
     */
    @Transactional
    public boolean autoConfirm(Long orderId) {
        TradeOrder order = locked(orderId);
        if (order.getStatus() != OrderStatus.CONFIRMING) {
            return false;
        }
        if (order.getUpdatedAt().isAfter(autoConfirmDeadline())) {
            return false;
        }
        completeEscrow(order, OrderStatus.COMPLETED);
        notificationService.push(order.getBuyerId(), AUTO_CONFIRMED,
                "你有一笔订单超时未确认，系统已自动放款给接单者", order.getId());
        notificationService.push(order.getSellerId(), AUTO_CONFIRMED,
                "买家超时未确认，赏金已自动到账", order.getId());
        return true;
    }

    /** 到期前提醒买家，同一交付只提醒一次（以交付时间为界去重） */
    @Transactional
    public void remindBeforeAutoConfirm(Long orderId) {
        TradeOrder order = locked(orderId);
        if (order.getStatus() != OrderStatus.CONFIRMING) {
            return;
        }
        LocalDateTime now = LocalDateTime.now();
        LocalDateTime remindFrom = now.minusHours(Math.max(0, tradeProperties.getAutoConfirmHours()
                - tradeProperties.getConfirmRemindBeforeHours()));
        if (order.getUpdatedAt().isAfter(remindFrom) || order.getUpdatedAt().isBefore(autoConfirmDeadline())) {
            return;
        }
        if (notificationService.hasNotificationSince(order.getBuyerId(), CONFIRM_REMINDER,
                orderId, order.getUpdatedAt())) {
            return;
        }
        notificationService.push(order.getBuyerId(), CONFIRM_REMINDER,
                "订单还有 " + tradeProperties.getConfirmRemindBeforeHours()
                        + " 小时将自动确认，如有异议请尽快处理", orderId, now);
    }

    LocalDateTime autoConfirmDeadline() {
        return LocalDateTime.now().minusHours(tradeProperties.getAutoConfirmHours());
    }

    @Transactional
    public TradeOrder cancel(Long orderId, Long operatorId) {
        return cancel(orderId, operatorId, null);
    }

    /**
     * 取消分级：待接单时取消全额退，进行中取消扣 10% 给卖家。
     *
     * <p>卖家、管理员取消仍被拒绝——S5 不给这两方开单方面退出权，
     * 卖家想脱身只能走申诉，管理员走裁决，否则「接单后随时能甩手」会成为漏洞。
     */
    @Transactional
    public TradeOrder cancel(Long orderId, Long operatorId, String reason) {
        TradeOrder order = locked(orderId);
        if (!operatorId.equals(order.getBuyerId())) {
            throw new BizException("只有发布者可取消");
        }
        if (order.getStatus() != OrderStatus.PENDING && order.getStatus() != OrderStatus.IN_PROGRESS) {
            throw new BizException("订单状态不允许取消");
        }
        if (reason != null && reason.strip().length() > 200) {
            throw new BizException("取消原因不能超过 200 字");
        }

        BigDecimal penalty = order.getStatus() == OrderStatus.IN_PROGRESS && order.getSellerId() != null
                ? order.getAmount().multiply(CANCEL_PENALTY_RATE).setScale(2, RoundingMode.HALF_UP)
                : BigDecimal.ZERO;
        if (penalty.signum() > 0) {
            // 退款 + 违约金必须等于订单金额，托管款正好分完，不多冻也不少退
            walletService.settleSplit(order.getBuyerId(), order.getSellerId(),
                    order.getAmount().subtract(penalty), penalty, order.getId());
        } else {
            walletService.unfreeze(order.getBuyerId(), order.getAmount(), order.getId());
        }

        LocalDateTime now = LocalDateTime.now();
        order.setStatus(OrderStatus.CANCELLED);
        order.setCancelBy("BUYER");
        order.setCancelReason(reason == null || reason.isBlank() ? null : reason.strip());
        order.setCancelPenalty(penalty);
        order.setCancelledAt(now);
        order.setUpdatedAt(now);
        orderRepository.save(order);

        TradePost post = postRepository.findById(order.getPostId())
                .orElseThrow(() -> new BizException("交易帖不存在"));
        closePostIfBounty(post);

        if (order.getSellerId() != null) {
            String message = penalty.signum() > 0
                    ? "买家取消订单，已支付违约金 ¥" + penalty.toPlainString()
                    : "订单已被取消";
            notificationService.push(order.getSellerId(), "ORDER_CANCELLED", message, order.getId());
        }
        return order;
    }

    /** 售后结算结果：申请多少、实际退了多少、还差多少、订单落到哪个状态 */
    public record AfterSaleSettlement(BigDecimal requested, BigDecimal refunded,
                                      BigDecimal outstanding, OrderStatus orderStatus) {
    }

    /**
     * 完成的订单进入售后处理中。
     *
     * <p>售后不动 DISPUTED：钱已经放给卖家了，没有"托管中"这个状态可回退，
     * 把订单塞回争议态会让对账的托管总额凭空多一笔。
     */
    @Transactional
    public TradeOrder markAfterSale(Long orderId, Long buyerId) {
        TradeOrder order = locked(orderId);
        if (!buyerId.equals(order.getBuyerId())) {
            throw new BizException("只有买家可以发起售后追索");
        }
        if (order.getStatus() != OrderStatus.COMPLETED) {
            throw new BizException("只有已完成的订单可以发起售后");
        }
        LocalDateTime deadline = afterSaleDeadline(order);
        if (deadline == null || LocalDateTime.now().isAfter(deadline)) {
            throw new BizException("已超过 " + AFTER_SALE_DAYS + " 天售后期限");
        }
        if (nz(order.getRefundedAmount()).compareTo(order.getAmount()) >= 0) {
            throw new BizException("该订单已全额退款");
        }
        order.setStatus(OrderStatus.AFTER_SALE);
        order.setUpdatedAt(LocalDateTime.now());
        return orderRepository.save(order);
    }

    /** 撤回售后：订单回到已完成，不产生任何资金动作 */
    @Transactional
    public TradeOrder restoreFromAfterSale(Long orderId) {
        TradeOrder order = locked(orderId);
        if (order.getStatus() != OrderStatus.AFTER_SALE) {
            return order;
        }
        order.setStatus(OrderStatus.COMPLETED);
        order.setUpdatedAt(LocalDateTime.now());
        return orderRepository.save(order);
    }

    /**
     * 售后结算：从卖家可用余额里退款给买家。
     *
     * <p>余额不足时允许部分执行（甚至退 0），差额交给处罚单挂账。
     * 拒绝执行只会让案件永远挂着，买家一分钱拿不到，卖家也不欠账。
     */
    @Transactional
    public AfterSaleSettlement settleAfterSale(Long orderId, BigDecimal requested) {
        TradeOrder order = locked(orderId);
        if (order.getStatus() != OrderStatus.AFTER_SALE) {
            throw new BizException("订单不在售后处理中");
        }
        BigDecimal already = nz(order.getRefundedAmount());
        BigDecimal refundable = order.getAmount().subtract(already);
        BigDecimal want = requested == null ? BigDecimal.ZERO : requested;
        if (want.signum() < 0) {
            throw new BizException("退款金额不能为负数");
        }
        if (want.compareTo(refundable) > 0) {
            throw new BizException("退款金额不能超过剩余可退 " + refundable.toPlainString());
        }

        BigDecimal refunded = BigDecimal.ZERO;
        if (want.signum() > 0) {
            if (order.getSellerId() == null) {
                throw new BizException("订单缺少卖家，无法追索");
            }
            refunded = walletService.moveAvailableUpTo(order.getSellerId(), order.getBuyerId(), want,
                    orderId, "COMPENSATE_OUT", "COMPENSATE_IN", "售后追索退款");
        }

        BigDecimal total = already.add(refunded);
        order.setRefundedAmount(total);
        order.setStatus(total.compareTo(order.getAmount()) >= 0
                ? OrderStatus.REFUNDED : OrderStatus.COMPLETED);
        order.setUpdatedAt(LocalDateTime.now());
        orderRepository.save(order);

        if (order.getSellerId() != null) {
            notificationService.push(order.getSellerId(), "AFTER_SALE_SETTLED",
                    "售后追索已处理，退款 ¥" + refunded.toPlainString() + " 从其余额扣回", orderId);
        }
        return new AfterSaleSettlement(want, refunded, want.subtract(refunded), order.getStatus());
    }

    /**
     * 售后截止时间。历史订单没有 after_sale_deadline 列，
     * 用确认时间 + 7 天兜底——不能因为缺列就让老订单永久失去售后权。
     */
    public LocalDateTime afterSaleDeadline(TradeOrder order) {
        if (order.getAfterSaleDeadline() != null) {
            return order.getAfterSaleDeadline();
        }
        return order.getConfirmedAt() == null ? null : order.getConfirmedAt().plusDays(AFTER_SALE_DAYS);
    }

    private BigDecimal nz(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }

    public java.util.List<TradeOrder> ordersAsBuyer(Long userId) {
        return orderRepository.findByBuyerIdOrderByIdDesc(userId);
    }

    // Callers hold the order lock and have validated the transition.
    void completeEscrow(TradeOrder order, OrderStatus terminalStatus) {
        switch (terminalStatus) {
            case COMPLETED -> {
                walletService.settle(order.getBuyerId(), order.getSellerId(),
                        order.getAmount(), order.getId());
                // 售后期从这里起算；两处都写，避免某条完成路径漏掉窗口
                LocalDateTime now = LocalDateTime.now();
                order.setConfirmedAt(now);
                order.setAfterSaleDeadline(now.plusDays(AFTER_SALE_DAYS));
            }
            case CANCELLED -> walletService.unfreeze(order.getBuyerId(), order.getAmount(), order.getId());
            default -> throw new IllegalArgumentException("Expected a completed or cancelled order");
        }
        order.setStatus(terminalStatus);
        order.setUpdatedAt(LocalDateTime.now());
        TradePost post = postRepository.findById(order.getPostId())
                .orElseThrow(() -> new BizException("交易帖不存在"));
        closePostIfBounty(post);

        if (terminalStatus == OrderStatus.COMPLETED) {
            // 挂在这个漏斗上而不是 confirm()：核销码完成与超时自动确认走的是别的方法。
            // 裁决结案的订单由 settleDisputed 直接改状态、不经过这里，
            // 所以争议单不会拿到准时加分——同一笔交易不该既被判罚又领奖励。
            fulfilService.onOrderCompleted(order);
        }
    }

    /**
     * 按裁决单结清争议订单。金额必须与订单金额严格相等——裁决单写多少就动多少，
     * 不接受"多退一点"或"少给一点"的善意修正。
     */
    @Transactional
    public TradeOrder settleDisputed(Long orderId, BigDecimal refund, BigDecimal release) {
        TradeOrder order = locked(orderId);
        if (order.getStatus() != OrderStatus.DISPUTED) {
            throw new BizException("订单不在争议中，无法执行裁决");
        }
        BigDecimal safeRefund = refund == null ? BigDecimal.ZERO : refund;
        BigDecimal safeRelease = release == null ? BigDecimal.ZERO : release;
        if (safeRefund.add(safeRelease).compareTo(order.getAmount()) != 0) {
            throw new BizException("裁决金额与订单金额不一致");
        }
        walletService.settleSplit(order.getBuyerId(), order.getSellerId(), safeRefund, safeRelease, orderId);

        order.setStatus(safeRelease.signum() > 0 ? OrderStatus.COMPLETED : OrderStatus.CANCELLED);
        order.setUpdatedAt(LocalDateTime.now());
        if (order.getStatus() == OrderStatus.COMPLETED) {
            LocalDateTime now = LocalDateTime.now();
            order.setConfirmedAt(now);
            order.setAfterSaleDeadline(now.plusDays(AFTER_SALE_DAYS));
        }
        orderRepository.save(order);

        TradePost post = postRepository.findById(order.getPostId())
                .orElseThrow(() -> new BizException("交易帖不存在"));
        closePostIfBounty(post);
        return order;
    }

    public java.util.List<TradeOrder> ordersAsSeller(Long userId) {
        return orderRepository.findBySellerIdOrderByIdDesc(userId);
    }
}

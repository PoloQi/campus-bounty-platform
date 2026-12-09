package com.campus.bounty.trade;

import com.campus.bounty.common.BizException;
import com.campus.bounty.credit.CreditProperties;
import com.campus.bounty.credit.FulfilService;
import com.campus.bounty.credit.FulfilService.Summary;
import com.campus.bounty.credit.FulfilTier;
import com.campus.bounty.notification.NotificationService;
import com.campus.bounty.provider.ServiceProviderService;
import com.campus.bounty.provider.ServiceSlot;
import com.campus.bounty.provider.ServiceSlotService;
import com.campus.bounty.provider.dto.SlotView;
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

    /**
     * 售后窗口：完成当日起 7 天。校园交易里"用了两天才发现不对"很常见，一天太短
     */
    static final int AFTER_SALE_DAYS = 7;

    /** 申诉窗口：系统自动退款执行之日起 7 天，与售后同宽 */
    static final int RECLAIM_DAYS = 7;

    /** 自动退款留下的标记，也是「订单原本是取消」的唯一痕迹 */
    static final String CANCEL_BY_AUTO_REFUND = "AUTO_REFUND";

    private final TradeOrderRepository orderRepository;
    private final TradePostRepository postRepository;
    private final RefundClaimRepository refundClaimRepository;
    private final WalletService walletService;
    private final NotificationService notificationService;
    private final DeliveryService deliveryService;
    private final TradeProperties tradeProperties;
    private final CreditProperties creditProperties;
    private final FulfilService fulfilService;
    private final ServiceSlotService slotService;
    private final ServiceProviderService providerService;

    /** 两种拦截要说清是哪一种：并发单数满了与订单金额超限，用户的下一步动作完全不同 */
    private String rejectionReason(Summary entitlement, long active, BigDecimal amount) {
        FulfilTier tier = entitlement.tier();
        String points = entitlement.fulfilPoints() == null ? "12.0" : entitlement.fulfilPoints().toPlainString();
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
    public TradeOrder buy(Long postId, Long buyerId, Long slotId) {
        return buy(postId, buyerId, slotId, null, UUID.randomUUID());
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public TradeOrder buy(Long postId, Long buyerId, Long slotId, UUID requestId) {
        return buy(postId, buyerId, slotId, null, requestId);
    }

    /**
     * 购买技能服务：预约类必须指定一个可预约档期；按件计价用 {@code itemCount} 说明买几件。
     *
     * <p>锁顺序固定为<b>帖子 → 档期</b>。帖锁先把同一帖的并发购买串行化，档期锁再保证
     * 「这一条档期」不会被两个线程同时判为可买；最后 {@code uk_service_slot_order}
     * 兜住任何绕过前两道锁的路径。三层都在，才有底气说「一档不会卖两次」。
     *
     * <p>幂等查询放在帖锁之后、档期校验之前：同一 Idempotency-Key 重放时，
     * 档期此刻已经是 BOOKED（被自己上一次请求占掉的），若先校验档期就会把一次
     * 成功的重试变成「这个时段已经被约走」——同一个买家看到两条互相矛盾的结果。
     *
     * @param itemCount 按件计价的件数；其余成交方式为 null，忽略该值
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public TradeOrder buy(Long postId, Long buyerId, Long slotId, Integer itemCount, UUID requestId) {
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
        // 放在幂等查询之后：同一请求在服务者被暂停后重放，仍应返回原来那笔订单，
        // 而不是把一次成功的下单变成一条错误
        if (providerService.approvedOf(post.getPublisherId()).isEmpty()) {
            throw new BizException("该服务者当前不可接受预约");
        }
        // 四种成交方式的分岔只在「金额从哪来、到期从哪算」：
        // 直购与按件都没有档期，时限从下单时刻起算，区别只在金额乘不乘件数；
        // 预约固定价的金额就是标价、时限从时段结束起算；
        // 按时长计价的金额由档期长度决定，因此必须先锁到档期才能知道买家要付多少。
        ServiceBillingMode mode = ServiceBillingMode.of(post);
        ServiceSlot slot = null;
        Integer items = null;
        BigDecimal amount;
        LocalDateTime dueAt;
        switch (mode) {
            case DIRECT -> {
                amount = post.getPrice();
                dueAt = LocalDateTime.now().plusHours(creditProperties.getServiceDueHours());
            }
            case PER_ITEM -> {
                items = ServicePricing.requireItemCount(itemCount);
                amount = ServicePricing.perItemAmount(post.getPrice(), items);
                // 单价是可以事后调高的，件数又是买家自己填的：两者相乘极易突破单笔上限，
                // 必须在冻结之前拦下，而不是让买家看到一笔「扣款失败」的订单
                requireWithinPublishCap(post.getPublisherId(), amount, "请减少件数");
                dueAt = LocalDateTime.now().plusHours(creditProperties.getServiceDueHours());
            }
            case FIXED_SLOT -> {
                slot = slotService.lockForOrder(postId, slotId, post);
                amount = post.getPrice();
                dueAt = slot.getEndAt().plusHours(creditProperties.getServiceDueHours());
            }
            case HOURLY_SLOT -> {
                slot = slotService.lockForOrder(postId, slotId, post);
                amount = ServicePricing.hourlyAmount(post.getPrice(), slot.getStartAt(), slot.getEndAt());
                requireWithinPublishCap(post.getPublisherId(), amount, "请缩短预约时长");
                dueAt = slot.getEndAt().plusHours(creditProperties.getServiceDueHours());
            }
            default -> throw new IllegalStateException("未知的成交方式：" + mode);
        }

        TradeOrder order = new TradeOrder();
        order.setPostId(postId);
        order.setBuyerId(buyerId);
        order.setSellerId(post.getPublisherId());
        order.setPurchaseRequestId(purchaseRequestId);
        order.setAmount(amount);
        order.setItemCount(items);
        order.setStatus(OrderStatus.IN_PROGRESS);
        // 预约类订单的约定完成时间从「约好的时段结束」起算，不再从下单时刻起算：
        // 买的是 3 天后 14:00-16:00，交付期限就该是那天 16:00 + 余量，
        // 而不是下单那一刻 + 24 小时——后者会让一笔下周的预约在今天就显示「已超时」。
        // 一口价直购与按件计价没有时段可用，只能从下单时刻起算（见上面的 switch）
        order.setDueAt(dueAt);
        orderRepository.save(order);
        if (slot != null) {
            slotService.occupy(slot, order.getId());
        }

        walletService.freeze(buyerId, amount, order.getId());
        notificationService.push(post.getPublisherId(), "ORDER_CREATED", "你的服务有新订单", order.getId());
        return order;
    }

    /** 按小时或按件算下来的金额也不能突破服务者当下的发布上限：单价是可以事后调高的 */
    private void requireWithinPublishCap(Long publisherId, BigDecimal amount, String suggestion) {
        FulfilTier tier = fulfilService.summaryOf(publisherId).tier();
        if (tier.canPublish(amount)) {
            return;
        }
        throw new BizException("这笔订单 ¥" + amount.toPlainString()
                + "，超过服务者当前单笔上限 ¥" + tier.publishCap().toPlainString() + "，" + suggestion);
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
                delivery == null ? null : DeliveryView.of(delivery));
        view.setReviewDeadline(ReviewService.reviewDeadline(order));
        // 协商单与违约金预估一起下发：前端要显示「正在协商什么」和「取消要付多少」，
        // 这两件事都由服务端算，客户端不能各写一份规则
        view.setRefundClaim(refundClaimRepository.findFirstByOrderIdOrderByIdDesc(orderId).orElse(null));
        view.setCancelPenaltyEstimate(cancelPenaltyEstimate(order));
        // 服务订单把约好的时段一起下发：双方在订单页最先确认的是「我们约的哪两个小时」
        view.setSlot(slotService.findByOrderId(orderId)
                .map(slot -> SlotView.of(slot, LocalDateTime.now()))
                .orElse(null));
        return view;
    }

    public DeliveryView deliveryView(Long orderId, Long userId) {
        TradeOrder order = orderRepository.findById(orderId)
                .orElseThrow(() -> new BizException("订单不存在"));
        if (!userId.equals(order.getBuyerId()) && !userId.equals(order.getSellerId())) {
            throw new BizException("你不是该订单参与方");
        }
        return DeliveryView.of(deliveryService.latest(orderId));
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
        if (post.getInvitedSellerId() != null && !post.getInvitedSellerId().equals(accepterId)) {
            throw new BizException("该悬赏为定向邀请，只有被邀请的同学可以接单");
        }
        // 邀请状态是「这条邀请还能不能被回应」的唯一判据：
        // 已撤回/已过期/已被拒绝的邀请不能再靠接单复活
        if (post.getInviteStatus() != null) {
            if (post.getInviteStatus() != InviteStatus.PENDING) {
                throw new BizException("邀请已处理，无法接单");
            }
            if (post.getInviteExpireAt() != null && !post.getInviteExpireAt().isAfter(LocalDateTime.now())) {
                throw new BizException("邀请已过期");
            }
        }
        if (hasElapsed(post, BountyDeadline.now())) {
            throw new BizException("接单截止时间已过，请等待发布者延长");
        }
        // 权益闸门放在所有状态校验之后、改状态之前：此时订单行已锁，不引入新锁顺序。
        // 并发下两个人可能同时通过计数——校园场景的并发量与 2 连接池下，
        // 为此再对 user 行加锁会让每次接单都串行，代价大于收益。
        Summary entitlement = fulfilService.summaryOf(accepterId);
        long active = orderRepository.countActiveAsSeller(accepterId);
        if (!entitlement.tier().canAccept((int) active, order.getAmount())) {
            throw new BizException(rejectionReason(entitlement, active, order.getAmount()));
        }
        order.setSellerId(accepterId);
        order.setStatus(OrderStatus.IN_PROGRESS);
        order.setUpdatedAt(LocalDateTime.now());
        orderRepository.save(order);
        post.setStatus(PostStatus.LOCKED);
        if (post.getInviteStatus() != null) {
            post.setInviteStatus(InviteStatus.ACCEPTED);
        }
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
        // 延长接单截止时邀请有效期同步后移：否则会出现「帖子还能接、邀请已过期」
        if (post.getInviteStatus() == InviteStatus.PENDING) {
            post.setInviteExpireAt(deadline);
        }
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
        deliveryService.create(order, request.note(), request.attachments());

        order.setStatus(OrderStatus.CONFIRMING);
        order.setUpdatedAt(LocalDateTime.now());
        TradeOrder saved = orderRepository.save(order);

        notificationService.push(order.getBuyerId(), "ORDER_DELIVERED",
                "对方已交付，请核对凭证后确认", order.getId());
        return saved;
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
     * 此刻取消要付的违约金。
     *
     * <p>前端拿它显示「取消将支付 ¥x」，与真正执行时同一个算法：
     * 两处各写一份比例，改规则时必然只改一处，然后弹窗说 4 元、扣款扣 5 元。
     */
    public BigDecimal cancelPenaltyEstimate(TradeOrder order) {
        if (order.getStatus() != OrderStatus.IN_PROGRESS || order.getSellerId() == null) {
            return BigDecimal.ZERO;
        }
        return order.getAmount().multiply(CANCEL_PENALTY_RATE).setScale(2, RoundingMode.HALF_UP);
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
            // 协商中被取消会把协商单晾在半空：先撤申请，再决定要不要付违约金走人
            throw new BizException(order.getStatus() == OrderStatus.REFUNDING
                    ? "退款协商进行中，请先撤回退款申请或等协商结束"
                    : "订单状态不允许取消");
        }
        if (reason != null && reason.strip().length() > 200) {
            throw new BizException("取消原因不能超过 200 字");
        }

        BigDecimal penalty = cancelPenaltyEstimate(order);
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
        // 档期释放与订单状态在同一事务：先改状态再放档期，任何一步失败都整体回滚，
        // 不会出现「订单取消了但时段还锁着」这种只能靠人工修的错账
        slotService.onOrderTerminal(order, OrderStatus.CANCELLED);

        TradePost post = postRepository.findById(order.getPostId())
                .orElseThrow(() -> new BizException("交易帖不存在"));
        closePostIfBounty(post);
        // 钱已在上面处理完（全额解冻或扣违约金），这里只同步邀请状态。
        // 不能走 cancelPending：那会再解冻一次，托管余额凭空多一笔
        if (post.getInviteStatus() == InviteStatus.PENDING) {
            post.setInviteStatus(InviteStatus.WITHDRAWN);
            postRepository.save(post);
        }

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
     * 接单者申诉「系统自动退款」：把订单推进追回态。
     *
     * <p>只认 {@code AUTO_REFUNDED}：协商一致退的款是他自己点头的，事后反悔没有正当性；
     * 裁决退的款有复核通道，不该再开一条并行的申诉路。自动退款恰恰是唯一
     * 「他可能根本不知情」的结果——系统替他做了决定，必须给他一个说理的地方。
     *
     * <p>窗口按退款执行时刻起算 7 天，与售后同宽：都是「事后过几天才发现」的时间尺度。
     */
    @Transactional
    public TradeOrder markSellerReclaim(Long orderId, Long sellerId) {
        TradeOrder order = locked(orderId);
        if (!sellerId.equals(order.getSellerId())) {
            throw new BizException("只有接单者可以申诉退款决定");
        }
        if (order.getStatus() != OrderStatus.CANCELLED && order.getStatus() != OrderStatus.COMPLETED) {
            throw new BizException("当前订单状态不能申诉退款");
        }
        RefundClaim claim = refundClaimRepository.findFirstByOrderIdOrderByIdDesc(orderId).orElse(null);
        if (claim == null || claim.getStatus() != RefundClaimStatus.AUTO_REFUNDED) {
            throw new BizException("只有系统超时自动退款的订单可以申诉");
        }
        if (nz(order.getRefundedAmount()).signum() <= 0) {
            throw new BizException("该订单没有可追回的退款");
        }
        LocalDateTime executedAt = claim.getClosedAt() == null ? claim.getUpdatedAt() : claim.getClosedAt();
        if (executedAt == null || LocalDateTime.now().isAfter(executedAt.plusDays(RECLAIM_DAYS))) {
            throw new BizException("已超过 " + RECLAIM_DAYS + " 天申诉期限");
        }
        order.setStatus(OrderStatus.RECLAIMING);
        order.setUpdatedAt(LocalDateTime.now());
        return orderRepository.save(order);
    }

    /**
     * 申诉结束后订单该回到哪里。
     *
     * <p>{@code cancelBy=AUTO_REFUND} 说明这笔自动退款是从「取消」来的（进行中订单被退回）；
     * 其余情况是售后退款，订单本身仍是「已完成」。订单一进 RECLAIMING 就丢了原状态，
     * 只能靠这条痕迹还原——不另开一列，是因为这个判断在订单生命周期里只此一处用得上。
     */
    public OrderStatus reclaimRestoreStatus(TradeOrder order) {
        return CANCEL_BY_AUTO_REFUND.equals(order.getCancelBy())
                ? OrderStatus.CANCELLED : OrderStatus.COMPLETED;
    }

    /** 撤回申诉：订单回到原状态（退款结果不变），不产生任何资金动作 */
    @Transactional
    public TradeOrder restoreFromReclaim(Long orderId, OrderStatus target) {        TradeOrder order = locked(orderId);
        if (order.getStatus() != OrderStatus.RECLAIMING) {
            return order;
        }
        order.setStatus(target == null ? OrderStatus.CANCELLED : target);
        order.setUpdatedAt(LocalDateTime.now());
        return orderRepository.save(order);
    }

    /**
     * 追回退款：从买家可用余额划回卖家。
     *
     * <p>与售后的 {@link #refundFromSellerBalance} 互为镜像，都只动「可用余额」——
     * 这笔钱早就离开托管了，再去碰冻结款等于让对账多出一笔无主资金。
     *
     * <p>{@code refundedAmount} 同步扣减：它是「买家实际留下了多少」这个事实账，
     * 追回多少就要减多少，否则下次售后会按虚高的已退额算出可退额。
     *
     * @param restoreTo 追回后订单回到哪个状态：原来取消的回取消，原来完成的回完成
     * @return 实际追回金额，可能小于申请额
     */
    @Transactional
    public BigDecimal reclaimFromBuyer(TradeOrder order, BigDecimal requested, OrderStatus restoreTo) {
        if (order.getStatus() != OrderStatus.RECLAIMING) {
            throw new BizException("订单不在申诉追回中");
        }
        BigDecimal refunded = nz(order.getRefundedAmount());
        BigDecimal want = requested == null ? BigDecimal.ZERO : requested.min(refunded);
        if (want.signum() < 0) {
            throw new BizException("追回金额不能为负数");
        }

        BigDecimal actual = BigDecimal.ZERO;
        if (want.signum() > 0) {
            if (order.getSellerId() == null) {
                throw new BizException("订单缺少卖家，无法追回");
            }
            actual = walletService.moveAvailableUpTo(order.getBuyerId(), order.getSellerId(), want,
                    order.getId(), "CLAWBACK_OUT", "CLAWBACK_IN", "自动退款申诉追回");
        }

        order.setRefundedAmount(refunded.subtract(actual));
        order.setStatus(restoreTo == null ? OrderStatus.CANCELLED : restoreTo);
        order.setUpdatedAt(LocalDateTime.now());
        orderRepository.save(order);
        return actual;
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
        BigDecimal refundable = order.getAmount().subtract(nz(order.getRefundedAmount()));
        BigDecimal want = requested == null ? BigDecimal.ZERO : requested;
        if (want.signum() < 0) {
            throw new BizException("退款金额不能为负数");
        }
        if (want.compareTo(refundable) > 0) {
            throw new BizException("退款金额不能超过剩余可退 " + refundable.toPlainString());
        }

        BigDecimal refunded = refundFromSellerBalance(order, want);
        if (order.getSellerId() != null) {
            notificationService.push(order.getSellerId(), "AFTER_SALE_SETTLED",
                    "售后追索已处理，退款 ¥" + refunded.toPlainString() + " 从其余额扣回", orderId);
        }
        return new AfterSaleSettlement(want, refunded, want.subtract(refunded), order.getStatus());
    }

    /**
     * 从卖家可用余额退款给买家，扣到余额为止。
     *
     * <p>售后裁决与「协商一致退款」共用这一段：两条路只是入口不同，
     * 到钱这一步必须是同一套代码——否则迟早出现一条路允许把余额扣成负数。
     *
     * @return 实际退回的金额，可能小于申请额
     */
    @Transactional
    public BigDecimal refundFromSellerBalance(TradeOrder order, BigDecimal requested) {
        if (order.getStatus() != OrderStatus.COMPLETED && order.getStatus() != OrderStatus.AFTER_SALE) {
            throw new BizException("只有已完成或售后中的订单可以从余额追索");
        }
        BigDecimal refundable = order.getAmount().subtract(nz(order.getRefundedAmount()));
        BigDecimal want = requested == null ? BigDecimal.ZERO : requested.min(refundable);
        if (want.signum() < 0) {
            throw new BizException("退款金额不能为负数");
        }

        BigDecimal refunded = BigDecimal.ZERO;
        if (want.signum() > 0) {
            if (order.getSellerId() == null) {
                throw new BizException("订单缺少卖家，无法追索");
            }
            refunded = walletService.moveAvailableUpTo(order.getSellerId(), order.getBuyerId(), want,
                    order.getId(), "COMPENSATE_OUT", "COMPENSATE_IN", "售后退款");
        }

        BigDecimal total = nz(order.getRefundedAmount()).add(refunded);
        order.setRefundedAmount(total);
        order.setStatus(total.compareTo(order.getAmount()) >= 0
                ? OrderStatus.REFUNDED : OrderStatus.COMPLETED);
        order.setUpdatedAt(LocalDateTime.now());
        orderRepository.save(order);
        return refunded;
    }

    @Transactional
    public BigDecimal closeByRefundAgreement(TradeOrder order, BigDecimal refund) {
        return closeByRefundAgreement(order, refund, "AGREEMENT");
    }

    /**
     * 协商一致 / 系统自动退款，提前结束：托管款按「退买家 / 放卖家」拆开，订单以取消收尾。
     *
     * <p>退全额时订单不置 {@code REFUNDED}：那个状态表示「做完了又被退掉」，
     * 这里是一次没走完的交易被终止，记在 {@code CANCELLED} 才是准确的事实。
     *
     * <p>与买家单方面取消的区别：这条路径不收违约金。协商一致没有违约方；
     * 超时自动退款也不罚——卖家只是丢了这笔生意，不该再被扣一笔。
     *
     * @param cancelBy {@code AGREEMENT} 双方谈成，或 {@code AUTO_REFUND} 超时系统代退
     * @return 实际退回买家的金额
     */
    @Transactional
    public BigDecimal closeByRefundAgreement(TradeOrder order, BigDecimal refund, String cancelBy) {
        if (order.getStatus() != OrderStatus.REFUNDING) {
            throw new BizException("订单不在退款协商中");
        }
        if (order.getSellerId() == null) {
            throw new BizException("订单缺少卖家，无法结算");
        }
        BigDecimal safeRefund = refund == null ? BigDecimal.ZERO : refund.setScale(2, RoundingMode.HALF_UP);
        if (safeRefund.signum() < 0 || safeRefund.compareTo(order.getAmount()) > 0) {
            throw new BizException("退款金额不在订单金额范围内");
        }
        BigDecimal release = order.getAmount().subtract(safeRefund);
        if (release.signum() > 0 && safeRefund.signum() > 0) {
            // 三条腿拆分：买家冻结减总额、买家可用加退款、卖家可用加放款
            walletService.settleSplit(order.getBuyerId(), order.getSellerId(), safeRefund, release, order.getId());
        } else if (release.signum() == 0) {
            walletService.unfreeze(order.getBuyerId(), order.getAmount(), order.getId(), "协商一致全额退款");
        } else {
            walletService.settle(order.getBuyerId(), order.getSellerId(), order.getAmount(), order.getId());
        }

        LocalDateTime now = LocalDateTime.now();
        order.setStatus(OrderStatus.CANCELLED);
        order.setCancelBy(cancelBy);
        order.setCancelPenalty(BigDecimal.ZERO);
        order.setRefundedAmount(safeRefund);
        order.setCancelledAt(now);
        order.setUpdatedAt(now);
        orderRepository.save(order);

        TradePost post = postRepository.findById(order.getPostId())
                .orElseThrow(() -> new BizException("交易帖不存在"));
        closePostIfBounty(post);
        // 协商一致 / 超时自动退款：这笔交易没做成，时段要还给人。
        // 到期未开始则重新开放，已过期则作废（见 ServiceSlotService#release）
        slotService.onOrderTerminal(order, OrderStatus.CANCELLED);
        return safeRefund;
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
        // 完成置 COMPLETED，取消则释放档期。挂在 completeEscrow 上而不是 confirm()：
        // 超时自动确认走的是另一个入口，两边都要走到同一个收口点
        slotService.onOrderTerminal(order, terminalStatus);

        if (terminalStatus == OrderStatus.COMPLETED) {
            // 挂在这个漏斗上而不是 confirm()：超时自动确认走的是另一个入口。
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
        // 裁决退了全额（release 为 0）时订单一律落 CANCELLED，时段释放；
        // 判给卖家一部分则落 COMPLETED，时段随之完成
        slotService.onOrderTerminal(order, order.getStatus());
        return order;
    }

    public java.util.List<TradeOrder> ordersAsSeller(Long userId) {
        return orderRepository.findBySellerIdOrderByIdDesc(userId);
    }
}

package com.campus.bounty.trade;

import com.campus.bounty.common.BizException;
import com.campus.bounty.notification.NotificationService;
import com.campus.bounty.notification.NotificationTypes;
import com.campus.bounty.trade.dto.InviteQuotaView;
import com.campus.bounty.trade.dto.InviteView;
import com.campus.bounty.user.User;
import com.campus.bounty.user.UserRepository;
import com.campus.bounty.wallet.WalletService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 定向邀请的状态机。
 *
 * <p>一条邀请有四种「没成」的结局：被拒、撤回、过期、发布者取消。
 * 四者的资金动作完全相同（解冻 + 订单取消 + 帖子关闭），只有状态与通知对象不同。
 * 所以它们<b>必须</b>收敛到同一个 {@link #cancelPending} 里——
 * 各写一套的结果是某一条路径忘了解冻，钱永远冻在托管里。
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class InviteService {
    /** 单次过期扫描上限：共享库只有 2 个连接，一轮扫太多会把正常下单挤在后面 */
    private static final int EXPIRE_BATCH = 100;

    private final TradePostRepository postRepository;
    private final TradeOrderRepository orderRepository;
    private final UserRepository userRepository;
    private final WalletService walletService;
    private final NotificationService notificationService;
    private final InviteBlockRepository blockRepository;
    private final TradeProperties tradeProperties;

    // ---------------------------------------------------------------- 发布前闸门

    /**
     * 发布邀请前的两道闸：被屏蔽、当日配额。
     *
     * <p>被屏蔽时的文案统一成「对方当前不接受邀请」：说「你被屏蔽了」
     * 等于把拒绝这件事变成一次公开表态，而平台不该替任何一方转达敌意。
     */
    public void assertCanInvite(Long publisherId, Long inviteeId) {
        if (blockRepository.existsByInviteeIdAndPublisherId(inviteeId, publisherId)) {
            throw new BizException("对方当前不接受邀请");
        }
        InviteQuotaView quota = quota(publisherId);
        if (quota.remaining() <= 0) {
            throw new BizException("今日邀请已达上限 " + quota.limit() + " 次，剩余 0 次。明天再来，或直接公开发布悬赏");
        }
    }

    public InviteQuotaView quota(Long publisherId) {
        LocalDateTime start = LocalDate.now().atStartOfDay();
        long used = postRepository.countInvitesCreatedSince(publisherId, start);
        int limit = tradeProperties.getInviteDailyQuota();
        int consumed = (int) Math.min(limit, used);
        return new InviteQuotaView(limit, consumed, Math.max(0, limit - consumed), start.plusDays(1));
    }

    // ---------------------------------------------------------------- 收件箱

    /** @param box {@code received} 收到的（默认）或 {@code sent} 我发出的 */
    public List<InviteView> inbox(Long userId, String box) {
        boolean sent = "sent".equalsIgnoreCase(box);
        List<TradePost> posts = sent
                ? postRepository.findByPublisherIdAndInvitedSellerIdIsNotNullOrderByIdDesc(userId)
                : postRepository.findByInvitedSellerIdOrderByIdDesc(userId);
        return views(posts, sent);
    }

    private List<InviteView> views(List<TradePost> posts, boolean includeInvitee) {
        if (posts.isEmpty()) {
            return List.of();
        }
        Map<Long, TradeOrder> orders = orderRepository.findByPostIdIn(
                        posts.stream().map(TradePost::getId).toList())
                .stream()
                .collect(Collectors.toMap(TradeOrder::getPostId, Function.identity(), (first, second) -> first));
        List<Long> userIds = posts.stream()
                .flatMap(post -> java.util.stream.Stream.of(post.getPublisherId(), post.getInvitedSellerId()))
                .filter(java.util.Objects::nonNull)
                .distinct()
                .toList();
        Map<Long, User> users = userRepository.findAllById(userIds).stream()
                .collect(Collectors.toMap(User::getId, Function.identity()));

        return posts.stream().map(post -> {
            TradeOrder order = orders.get(post.getId());
            User publisher = users.get(post.getPublisherId());
            User invitee = includeInvitee ? users.get(post.getInvitedSellerId()) : null;
            return new InviteView(post.getId(), order == null ? null : order.getId(),
                    post.getPublisherId(), displayName(publisher),
                    post.getTitle(), post.getPrice(), post.getCategory(), post.getDeadline(),
                    post.getStatus().name(), order == null ? null : order.getStatus().name(),
                    post.getCreatedAt(),
                    post.getInviteStatus() == null ? null : post.getInviteStatus().name(),
                    post.getInviteReadAt() != null, post.getInviteReadAt(), post.getInviteExpireAt(),
                    invitee == null ? null : invitee.getId(),
                    invitee == null ? null : displayName(invitee));
        }).toList();
    }

    // ---------------------------------------------------------------- 动作

    /** 被邀请人打开邀请。只锁帖子：这一步不碰钱，锁订单是多余的 */
    @Transactional
    public void markRead(Long postId, Long viewerId) {
        TradePost post = postRepository.findByIdForUpdate(postId)
                .orElseThrow(() -> new BizException("邀请不存在"));
        if (post.getInvitedSellerId() == null || !post.getInvitedSellerId().equals(viewerId)) {
            throw new BizException("邀请不存在");
        }
        if (post.getInviteReadAt() != null) {
            return;
        }
        post.setInviteReadAt(LocalDateTime.now());
        postRepository.save(post);
    }

    @Transactional
    public void reject(Long orderId, Long inviteeId, boolean block) {
        TradeOrder order = orderRepository.findByIdForUpdate(orderId)
                .orElseThrow(() -> new BizException("邀请不存在"));
        TradePost post = postRepository.findByIdForUpdate(order.getPostId())
                .orElseThrow(() -> new BizException("邀请不存在"));
        if (post.getInvitedSellerId() == null || !post.getInvitedSellerId().equals(inviteeId)
                || inviteeId.equals(order.getBuyerId())) {
            throw new BizException("邀请不存在");
        }
        if (post.getInviteStatus() == InviteStatus.REJECTED) {
            // 幂等：重复点击不重复解冻、不重复通知
            return;
        }
        cancelPending(order, post, "INVITEE", "被邀请人拒绝了邀请", InviteStatus.REJECTED);
        if (block) {
            block(inviteeId, post.getPublisherId());
        }
        notificationService.push(order.getBuyerId(), NotificationTypes.INVITE_REJECTED,
                "你邀请的「" + post.getTitle() + "」被拒绝了，赏金已解冻", post.getId());
    }

    @Transactional
    public void withdraw(Long orderId, Long publisherId) {
        TradeOrder order = orderRepository.findByIdForUpdate(orderId)
                .orElseThrow(() -> new BizException("邀请不存在"));
        TradePost post = postRepository.findByIdForUpdate(order.getPostId())
                .orElseThrow(() -> new BizException("邀请不存在"));
        if (!order.getBuyerId().equals(publisherId)) {
            throw new BizException("只有发布者可以撤回邀请");
        }
        if (post.getInviteStatus() == InviteStatus.WITHDRAWN) {
            return;
        }
        cancelPending(order, post, "PUBLISHER", "发布者撤回了邀请", InviteStatus.WITHDRAWN);
        if (post.getInvitedSellerId() != null) {
            notificationService.push(post.getInvitedSellerId(), NotificationTypes.INVITE_WITHDRAWN,
                    "「" + post.getTitle() + "」的邀请已被发布者撤回", post.getId());
        }
    }

    /**
     * 到期未回应。
     *
     * @return true 表示本次真的处理了（调用方据此统计日志）
     */
    @Transactional
    public boolean expireIfDue(Long orderId, LocalDateTime now) {
        TradeOrder order = orderRepository.findByIdForUpdate(orderId)
                .orElseThrow(() -> new BizException("订单不存在"));
        TradePost post = postRepository.findByIdForUpdate(order.getPostId())
                .orElseThrow(() -> new BizException("邀请不存在"));
        if (post.getInviteStatus() != InviteStatus.PENDING
                || post.getInviteExpireAt() == null
                || post.getInviteExpireAt().isAfter(now)) {
            return false;
        }
        cancelPending(order, post, "SYSTEM", "邀请到期未回应，赏金已自动解冻", InviteStatus.EXPIRED);
        notificationService.push(order.getBuyerId(), NotificationTypes.INVITE_EXPIRED,
                "你发出的「" + post.getTitle() + "」邀请已到期未回应，赏金已解冻", post.getId());
        return true;
    }

    /** 调度器入口：先取帖子 id，再逐条走短事务 */
    public List<Long> expiredPostIds(LocalDateTime now) {
        return postRepository.findExpiredInvitePostIds(now, PageRequest.of(0, EXPIRE_BATCH));
    }

    /**
     * 按帖子 id 处理过期。
     *
     * <p>先无锁读一次帖子：绝大多数扫描到的行会在这一步就被过滤掉
     * （已被接单、已撤回），没必要为它们去锁订单行。
     */
    @Transactional
    public boolean expireByPostId(Long postId, LocalDateTime now) {
        TradePost post = postRepository.findById(postId).orElse(null);
        if (post == null || post.getInviteStatus() != InviteStatus.PENDING) {
            return false;
        }
        TradeOrder order = orderRepository.findByPostId(postId).orElse(null);
        if (order == null) {
            return false;
        }
        return expireIfDue(order.getId(), now);
    }

    /**
     * 统一的取消原语。
     *
     * <p>顺序固定：解冻 → 订单取消 → 帖子关闭并落目标状态。
     * 状态守卫放在最前面：订单必须仍待接单、帖子仍 PENDING，
     * 否则说明别的路径已经处理过（接单/取消/另一条过期），这里直接拒绝，
     * 而不是「再解冻一次」。
     *
     * <p>调用方已持有 order 与 post 的写锁（锁顺序 order → post），
     * 所以这里不再加锁，避免同一事务重复锁同一行。
     */
    public void cancelPending(TradeOrder order, TradePost post, String cancelBy, String reason,
                              InviteStatus target) {
        if (order.getStatus() != OrderStatus.PENDING || order.getSellerId() != null) {
            throw new BizException("邀请已处理，无法再变更");
        }
        if (post.getInviteStatus() != InviteStatus.PENDING) {
            throw new BizException("邀请已处理，无法再变更");
        }
        walletService.unfreeze(order.getBuyerId(), order.getAmount(), order.getId());

        LocalDateTime now = LocalDateTime.now();
        order.setStatus(OrderStatus.CANCELLED);
        order.setCancelBy(cancelBy);
        order.setCancelReason(reason);
        order.setCancelledAt(now);
        order.setUpdatedAt(now);
        orderRepository.save(order);

        post.setStatus(PostStatus.CLOSED);
        post.setInviteStatus(target);
        postRepository.save(post);
    }

    private void block(Long inviteeId, Long publisherId) {
        if (blockRepository.existsByInviteeIdAndPublisherId(inviteeId, publisherId)) {
            return;
        }
        InviteBlock block = new InviteBlock();
        block.setInviteeId(inviteeId);
        block.setPublisherId(publisherId);
        try {
            blockRepository.saveAndFlush(block);
        } catch (DataIntegrityViolationException duplicate) {
            // 并发点两次：唯一键已经保证只有一行，这里吞掉即可
            log.debug("Invite block already exists for {} -> {}", inviteeId, publisherId);
        }
    }

    /** 昵称缺失时用中性标签，不回退 username（可能是学号） */
    private String displayName(User user) {
        if (user == null || user.getNickname() == null || user.getNickname().isBlank()) {
            return user == null ? "同学" : "同学 #" + user.getId();
        }
        return user.getNickname();
    }
}

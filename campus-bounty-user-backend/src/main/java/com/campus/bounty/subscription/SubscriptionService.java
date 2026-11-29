package com.campus.bounty.subscription;

import com.campus.bounty.common.BizException;
import com.campus.bounty.notification.NotificationRepository;
import com.campus.bounty.notification.NotificationService;
import com.campus.bounty.notification.NotificationTypes;
import com.campus.bounty.subscription.dto.SubscriptionView;
import com.campus.bounty.trade.TradePost;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 新单订阅。
 *
 * <p>刻意不用领域事件：发布事务与订阅推送必须在同一个连接上完成。
 * {@code @TransactionalEventListener(AFTER_COMMIT)} 会在原事务还占着连接时另开一个事务，
 * 2 连接池下这就是「一次发布吃掉两个连接」，比直接调用贵得多。
 *
 * <p>因此调用方（{@code TradePostService}）把这个方法整体包在 try/catch 里：
 * 订阅匹配失败不应该让一次已经冻结了赏金的发布回滚。
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class SubscriptionService {
    private final BountySubscriptionRepository subscriptionRepository;
    private final SubscriptionDigestRepository digestRepository;
    private final SubscriptionMatcher matcher;
    private final SubscriptionProperties properties;
    private final NotificationService notificationService;
    private final NotificationRepository notificationRepository;

    /**
     * 发布成功后调用。定向邀请不走这里——它只对一个人有意义。
     *
     * <p>不加 {@code @Transactional}：刻意复用发布方那条事务与那个连接。
     * 单独开事务（REQUIRES_NEW）在 2 连接池下会一边占着原连接一边抢第二条，
     * 发布高峰时会把大厅读请求一起拖住。
     */
    public void onPublished(TradePost post) {
        if (post == null || post.getInvitedSellerId() != null) {
            return;
        }
        List<BountySubscription> subscriptions = subscriptionRepository.findByEnabledTrue();
        if (subscriptions.isEmpty()) {
            // 没有任何订阅时完全静默：这是「默认关闭」的字面含义
            return;
        }
        LocalDate today = LocalDate.now();
        for (BountySubscription subscription : subscriptions) {
            if (!matcher.matches(subscription, post)) {
                continue;
            }
            deliver(subscription.getUserId(), post, today);
        }
    }

    private void deliver(Long userId, TradePost post, LocalDate today) {
        LocalDateTime since = today.atStartOfDay();
        long pushedToday = notificationRepository.countByUserIdAndTypeAndCreatedAtGreaterThanEqual(
                userId, NotificationTypes.BOUNTY_MATCH, since);
        if (pushedToday < properties.getDailyPushCap()) {
            notificationService.push(userId, NotificationTypes.BOUNTY_MATCH,
                    "新悬赏「" + truncate(post.getTitle(), 40) + "」符合你的订阅，赏金 ¥"
                            + post.getPrice().toPlainString() + "，分类 " + post.getCategory(),
                    post.getId());
            return;
        }
        mergeIntoDigest(userId, today);
    }

    /**
     * 超限后合并。同一天只留一条通知，只改数字，不再推 WS——
     * 否则「已合并 N 条」会连续弹 N 次，比逐条推送更吵。
     */
    private void mergeIntoDigest(Long userId, LocalDate today) {
        SubscriptionDigest digest = digestRepository.findByUserIdAndDigestDate(userId, today).orElse(null);
        if (digest == null) {
            digest = new SubscriptionDigest();
            digest.setUserId(userId);
            digest.setDigestDate(today);
            digest.setItemCount(1);
            digest = digestRepository.save(digest);
            Long notificationId = notificationService.pushWithId(userId,
                    NotificationTypes.BOUNTY_MATCH_DIGEST, digestContent(1), null);
            digest.setNotificationId(notificationId);
            digestRepository.save(digest);
            return;
        }
        digest.setItemCount(digest.getItemCount() + 1);
        digestRepository.save(digest);
        notificationService.rewriteContent(digest.getNotificationId(), digestContent(digest.getItemCount()));
    }

    private String digestContent(int count) {
        return "今天还有 " + count + " 条新悬赏符合你的订阅，已合并为这一条，去悬赏大厅看看";
    }

    private String truncate(String value, int max) {
        if (value == null) {
            return "";
        }
        return value.length() <= max ? value : value.substring(0, max) + "…";
    }

    // ---------------------------------------------------------------- 用户侧

    public List<SubscriptionView> mine(Long userId) {
        return subscriptionRepository.findByUserIdOrderByIdDesc(userId).stream()
                .map(SubscriptionView::of).toList();
    }

    @Transactional
    public SubscriptionView create(Long userId, String keyword, String category, BigDecimal minAmount) {
        String cleanKeyword = normalize(keyword, 50);
        String cleanCategory = normalize(category, 30);
        if (cleanKeyword == null && cleanCategory == null && minAmount == null) {
            throw new BizException("关键词、分类、最低赏金至少填一项");
        }
        if (minAmount != null && minAmount.signum() < 0) {
            throw new BizException("最低赏金不能为负数");
        }
        if (subscriptionRepository.countByUserId(userId) >= properties.getMaxPerUser()) {
            throw new BizException("最多保存 " + properties.getMaxPerUser() + " 条订阅");
        }
        BountySubscription subscription = new BountySubscription();
        subscription.setUserId(userId);
        subscription.setKeyword(cleanKeyword);
        subscription.setCategory(cleanCategory);
        subscription.setMinAmount(minAmount);
        subscription.setEnabled(true);
        return SubscriptionView.of(subscriptionRepository.save(subscription));
    }

    @Transactional
    public SubscriptionView setEnabled(Long userId, Long id, boolean enabled) {
        BountySubscription subscription = owned(userId, id);
        subscription.setEnabled(enabled);
        return SubscriptionView.of(subscriptionRepository.save(subscription));
    }

    @Transactional
    public void delete(Long userId, Long id) {
        subscriptionRepository.delete(owned(userId, id));
    }

    private BountySubscription owned(Long userId, Long id) {
        return subscriptionRepository.findByIdAndUserId(id, userId)
                .orElseThrow(() -> new BizException("订阅不存在"));
    }

    private String normalize(String value, int maxLength) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.length() > maxLength ? trimmed.substring(0, maxLength) : trimmed;
    }
}

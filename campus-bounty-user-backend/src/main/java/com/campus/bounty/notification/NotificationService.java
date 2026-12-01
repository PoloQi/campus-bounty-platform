package com.campus.bounty.notification;

import com.campus.bounty.common.BizException;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

@Service
@RequiredArgsConstructor
public class NotificationService {
    private final NotificationRepository notificationRepository;
    private final ApplicationEventPublisher events;

    public void push(Long userId, String type, String content, Long refId) {
        push(userId, type, content, refId, LocalDateTime.now());
    }

    public void push(Long userId, String type, String content, Long refId, LocalDateTime createdAt) {
        pushWithId(userId, type, content, refId, createdAt);
    }

    /** 同 {@link #push}，但返回落库后的 id：订阅汇总需要记住「改哪一条」 */
    public Long pushWithId(Long userId, String type, String content, Long refId) {
        return pushWithId(userId, type, content, refId, LocalDateTime.now());
    }

    public Long pushWithId(Long userId, String type, String content, Long refId, LocalDateTime createdAt) {
        return doPush(userId, type, content, refId, null, createdAt);
    }

    /**
     * 带触发者的推送，仅社区互动用。
     *
     * <p>单独起名而不是重载 {@code push}：两者第 5 个参数一个是 Long、一个是 LocalDateTime，
     * 用 {@code null} 调用时会编译期歧义，而这种错只会在某次改动后突然出现。
     */
    public void pushFrom(Long userId, String type, String content, Long refId, Long actorId) {
        doPush(userId, type, content, refId, actorId, LocalDateTime.now());
    }

    private Long doPush(Long userId, String type, String content, Long refId, Long actorId,
                        LocalDateTime createdAt) {
        Notification notification = new Notification();
        notification.setUserId(userId);
        notification.setType(type);
        notification.setContent(content);
        notification.setRefId(refId);
        notification.setActorId(actorId);
        notification.setCreatedAt(createdAt);
        Notification saved = notificationRepository.save(notification);
        // 只在这里发布一次。订阅方用 AFTER_COMMIT 投递，回滚的事务不会推给在线用户一条
        // 实际上并不存在的通知
        events.publishEvent(new NotificationPushed(saved.getId(), saved.getUserId(), saved.getType(),
                saved.getContent(), saved.getRefId(), saved.getCreatedAt()));
        return saved.getId();
    }

    /**
     * 只改内容，<b>不</b>发布实时事件。
     *
     * <p>订阅汇总每次累加都会改这条通知的数字；若每次都推一次 WS，
     * 「已合并 3 条」会连续弹三次，比逐条推送更吵。
     */
    @Transactional
    public void rewriteContent(Long notificationId, String content) {
        if (notificationId == null) {
            return;
        }
        notificationRepository.findById(notificationId).ifPresent(notification -> {
            notification.setContent(content);
            notificationRepository.save(notification);
        });
    }

    public boolean hasNotificationSince(Long userId, String type, Long refId, LocalDateTime since) {
        return notificationRepository.existsByUserIdAndTypeAndRefIdAndCreatedAtGreaterThanEqual(
                userId, type, refId, since);
    }

    /** 同上，但把「谁触发的」也纳入判断：同一帖子不同人点赞应各自通知 */
    public boolean hasNotificationSince(Long userId, String type, Long refId, Long actorId,
                                        LocalDateTime since) {
        return notificationRepository.existsByUserIdAndTypeAndRefIdAndActorIdAndCreatedAtGreaterThanEqual(
                userId, type, refId, actorId, since);
    }

    public List<Notification> list(Long userId) {
        return notificationRepository.findByUserIdOrderByIdDesc(userId);
    }

    @Transactional
    public void markRead(Long userId, Long id) {
        Notification notification = notificationRepository.findById(id)
                .orElseThrow(() -> new BizException("通知不存在"));
        if (!notification.getUserId().equals(userId)) {
            throw new BizException("无权操作");
        }
        notification.setRead(true);
        notificationRepository.save(notification);
    }
}

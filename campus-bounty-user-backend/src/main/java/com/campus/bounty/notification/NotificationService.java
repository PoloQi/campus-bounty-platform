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
        Notification notification = new Notification();
        notification.setUserId(userId);
        notification.setType(type);
        notification.setContent(content);
        notification.setRefId(refId);
        notification.setCreatedAt(createdAt);
        Notification saved = notificationRepository.save(notification);
        // 只在这里发布一次。订阅方用 AFTER_COMMIT 投递，回滚的事务不会推给在线用户一条
        // 实际上并不存在的通知
        events.publishEvent(new NotificationPushed(saved.getId(), saved.getUserId(), saved.getType(),
                saved.getContent(), saved.getRefId(), saved.getCreatedAt()));
    }

    public boolean hasNotificationSince(Long userId, String type, Long refId, LocalDateTime since) {
        return notificationRepository.existsByUserIdAndTypeAndRefIdAndCreatedAtGreaterThanEqual(
                userId, type, refId, since);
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

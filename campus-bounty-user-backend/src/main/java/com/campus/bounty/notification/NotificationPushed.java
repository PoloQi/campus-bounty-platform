package com.campus.bounty.notification;

import java.time.LocalDateTime;

/**
 * 站内通知已落库的领域事件。
 *
 * <p>通知的 27 个调用点全部经过 {@code NotificationService.push}，所以只在这一处发事件，
 * 不需要（也不应该）去改任何业务代码。
 */
public record NotificationPushed(Long notificationId, Long userId, String type,
                                 String content, Long refId, LocalDateTime createdAt) {
}

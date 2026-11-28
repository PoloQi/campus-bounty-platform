package com.campus.bounty.trade;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;

/**
 * 交付后的两个时钟：先提醒，再放款。
 * 两者都在后台跑，不依赖当事人点任何按钮——这是"沉默视为同意"能成立的前提。
 */
@Component
@RequiredArgsConstructor
@Slf4j
class AutoConfirmScheduler {
    private static final PageRequest BATCH = PageRequest.of(0, 100);

    private final TradeOrderRepository orderRepository;
    private final TradeOrderService orderService;
    private final TradeProperties tradeProperties;

    @Scheduled(initialDelayString = "${app.trade.auto-confirm-scan-ms:60000}",
            fixedDelayString = "${app.trade.auto-confirm-scan-ms:60000}")
    void sweep() {
        LocalDateTime deadline = orderService.autoConfirmDeadline();
        remind(deadline);
        autoConfirm(deadline);
    }

    private void remind(LocalDateTime deadline) {
        int hours = tradeProperties.getAutoConfirmHours();
        int before = tradeProperties.getConfirmRemindBeforeHours();
        // 自动确认时长比提醒提前量还短时，提醒窗口是空的，直接跳过
        if (hours <= before) {
            return;
        }
        LocalDateTime remindFrom = LocalDateTime.now().minusHours(hours - before);
        for (Long orderId : orderRepository.findConfirmReminderIds(
                remindFrom, deadline, TradeOrderService.CONFIRM_REMINDER, BATCH)) {
            try {
                orderService.remindBeforeAutoConfirm(orderId);
            } catch (RuntimeException error) {
                log.error("Unable to remind buyer for order {}", orderId, error);
            }
        }
    }

    private void autoConfirm(LocalDateTime deadline) {
        for (Long orderId : orderRepository.findAutoConfirmDueIds(deadline, BATCH)) {
            try {
                orderService.autoConfirm(orderId);
            } catch (RuntimeException error) {
                log.error("Unable to auto confirm order {}", orderId, error);
            }
        }
    }
}

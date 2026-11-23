package com.campus.bounty.trade;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 核销失败计数必须与"抛异常"解耦：外层事务会因 BizException 回滚，
 * 用 REQUIRES_NEW 单独提交，否则失败次数永远记不上，防暴力猜码形同没做。
 */
@Service
@RequiredArgsConstructor
class DeliveryAttemptRecorder {
    private final DeliveryRepository deliveryRepository;

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    int recordFailure(Long deliveryId) {
        Delivery delivery = deliveryRepository.findById(deliveryId).orElseThrow();
        delivery.setVerifyFailCount(delivery.getVerifyFailCount() + 1);
        return deliveryRepository.save(delivery).getVerifyFailCount();
    }
}

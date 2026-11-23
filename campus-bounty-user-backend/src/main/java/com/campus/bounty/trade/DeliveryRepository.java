package com.campus.bounty.trade;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface DeliveryRepository extends JpaRepository<Delivery, Long> {
    Optional<Delivery> findTopByOrderIdOrderByIdDesc(Long orderId);

    long countByOrderId(Long orderId);
}

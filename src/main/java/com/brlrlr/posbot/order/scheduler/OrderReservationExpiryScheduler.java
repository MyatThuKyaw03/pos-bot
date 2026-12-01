package com.brlrlr.posbot.order.scheduler;

import com.brlrlr.posbot.order.entity.Order;
import com.brlrlr.posbot.order.entity.OrderStatus;
import com.brlrlr.posbot.order.repository.OrderRepository;
import com.brlrlr.posbot.order.service.OrderReservationService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.OffsetDateTime;
import java.util.List;

@Slf4j
@Component
@RequiredArgsConstructor
public class OrderReservationExpiryScheduler {

    private final OrderRepository orderRepository;
    private final OrderReservationService orderReservationService;

    @Scheduled(fixedRateString = "${posbot.order.expiry-check-interval-ms:60000}")
    public int expireOverdueReservations() {
        OffsetDateTime now = OffsetDateTime.now();
        List<Order> expiredOrders = orderRepository.findAllByStatusAndExpiresAtBefore(
                OrderStatus.PENDING,
                now);

        int expiredCount = 0;
        for (Order order : expiredOrders) {
            try {
                orderReservationService.cancelOrExpireOrder(order.getId(), OrderStatus.EXPIRED);
                expiredCount++;
                log.info("Expired reservation order {} (orderNumber={}) for tenant {}",
                        order.getId(), order.getOrderNumber(), order.getTenantId());
            } catch (Exception ex) {
                log.warn("Failed to expire reservation order {}: {}", order.getId(), ex.getMessage());
            }
        }
        return expiredCount;
    }
}

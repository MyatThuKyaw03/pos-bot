package com.brlrlr.posbot.order.repository;

import com.brlrlr.posbot.order.entity.Order;
import com.brlrlr.posbot.order.entity.OrderStatus;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface OrderRepository extends JpaRepository<Order, UUID> {

    @EntityGraph(attributePaths = "items")
    Optional<Order> findByIdAndTenantId(UUID id, UUID tenantId);

    @EntityGraph(attributePaths = "items")
    Optional<Order> findByTenantIdAndOrderNumberIgnoreCase(UUID tenantId, String orderNumber);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @EntityGraph(attributePaths = "items")
    @Query("SELECT o FROM Order o WHERE o.id = :id AND o.tenantId = :tenantId")
    Optional<Order> findByIdAndTenantIdForUpdate(@Param("id") UUID id, @Param("tenantId") UUID tenantId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @EntityGraph(attributePaths = "items")
    @Query("SELECT o FROM Order o WHERE o.id = :id")
    Optional<Order> findByIdForUpdate(@Param("id") UUID id);

    @EntityGraph(attributePaths = "items")
    List<Order> findAllByTenantIdAndStatusOrderByCreatedAtDesc(UUID tenantId, OrderStatus status);

    @EntityGraph(attributePaths = "items")
    List<Order> findAllByTenantIdOrderByCreatedAtDesc(UUID tenantId);

    @EntityGraph(attributePaths = "items")
    List<Order> findAllByStatusAndExpiresAtBefore(OrderStatus status, OffsetDateTime now);
}

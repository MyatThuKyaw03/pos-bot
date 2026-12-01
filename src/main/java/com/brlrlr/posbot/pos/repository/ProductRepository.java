package com.brlrlr.posbot.pos.repository;

import com.brlrlr.posbot.pos.entity.Product;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface ProductRepository extends JpaRepository<Product, UUID> {

    List<Product> findAllByTenantIdOrderBySkuAsc(UUID tenantId);

    Optional<Product> findByIdAndTenantId(UUID id, UUID tenantId);

    Optional<Product> findByTenantIdAndSku(UUID tenantId, String sku);

    boolean existsByTenantIdAndSku(UUID tenantId, String sku);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT p FROM Product p WHERE p.id = :id AND p.tenantId = :tenantId")
    Optional<Product> findByIdAndTenantIdForUpdate(@Param("id") UUID id, @Param("tenantId") UUID tenantId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT p FROM Product p WHERE p.tenantId = :tenantId AND p.sku = :sku")
    Optional<Product> findByTenantIdAndSkuForUpdate(@Param("tenantId") UUID tenantId, @Param("sku") String sku);

    @Query("""
            SELECT p FROM Product p
            WHERE p.tenantId = :tenantId
              AND p.isActive = true
              AND (p.totalStock - p.reservedStock) > 0
            ORDER BY p.sku ASC
            """)
    List<Product> findAllActiveInStockByTenantId(@Param("tenantId") UUID tenantId);

    @Query("""
            SELECT p FROM Product p
            WHERE p.tenantId = :tenantId
              AND p.isActive = true
              AND (p.totalStock - p.reservedStock) > 0
              AND (:keyword IS NULL OR :keyword = ''
                   OR LOWER(p.name) LIKE LOWER(CONCAT('%', :keyword, '%'))
                   OR LOWER(p.sku) LIKE LOWER(CONCAT('%', :keyword, '%')))
            ORDER BY p.sku ASC
            """)
    List<Product> searchActiveProducts(@Param("tenantId") UUID tenantId, @Param("keyword") String keyword);
}

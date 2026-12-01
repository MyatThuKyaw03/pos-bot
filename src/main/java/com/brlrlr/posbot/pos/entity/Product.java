package com.brlrlr.posbot.pos.entity;

import com.brlrlr.posbot.common.exception.InsufficientStockException;
import com.brlrlr.posbot.common.exception.ResourceNotFoundException;
import com.brlrlr.posbot.pos.model.ProductVariant;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import jakarta.persistence.Version;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Entity
@Table(
        name = "products",
        uniqueConstraints = {
                @UniqueConstraint(name = "uq_products_tenant_sku", columnNames = {"tenant_id", "sku"})
        }
)
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class Product {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "tenant_id", nullable = false, updatable = false)
    private UUID tenantId;

    @Column(name = "sku", nullable = false, length = 100)
    private String sku;

    @Column(name = "name", nullable = false, length = 255)
    private String name;

    @Column(name = "category", length = 64)
    private String category;

    @Builder.Default
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "variant_attributes", nullable = false)
    private Map<String, String> variantAttributes = new LinkedHashMap<>();

    @Builder.Default
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "variants")
    private List<ProductVariant> variants = new ArrayList<>();

    @Column(name = "price", nullable = false, precision = 18, scale = 2)
    private BigDecimal price;

    @Column(name = "total_stock", nullable = false)
    private Integer totalStock;

    @Column(name = "reserved_stock", nullable = false)
    private Integer reservedStock;

    @Column(name = "is_active", nullable = false)
    private Boolean isActive;

    @Version
    @Column(name = "version", nullable = false)
    private Long version;

    @PrePersist
    public void prePersist() {
        if (this.id == null) {
            this.id = UUID.randomUUID();
        }
        if (this.totalStock == null) {
            this.totalStock = 0;
        }
        if (this.reservedStock == null) {
            this.reservedStock = 0;
        }
        if (this.isActive == null) {
            this.isActive = true;
        }
        if (this.variantAttributes == null) {
            this.variantAttributes = new LinkedHashMap<>();
        }
        if (this.variants == null) {
            this.variants = new ArrayList<>();
        }
        if (hasVariants()) {
            recalculateParentStockFromVariants();
        } else {
            validateStockInvariant(this.totalStock, this.reservedStock);
        }
    }

    @PreUpdate
    public void preUpdate() {
        if (this.variantAttributes == null) {
            this.variantAttributes = new LinkedHashMap<>();
        }
        if (this.variants == null) {
            this.variants = new ArrayList<>();
        }
        if (hasVariants()) {
            recalculateParentStockFromVariants();
        } else {
            validateStockInvariant(this.totalStock, this.reservedStock);
        }
    }

    public int getAvailableStock() {
        int total = this.totalStock != null ? this.totalStock : 0;
        int reserved = this.reservedStock != null ? this.reservedStock : 0;
        return total - reserved;
    }

    public void adjustStock(int delta) {
        int newTotal = (this.totalStock != null ? this.totalStock : 0) + delta;
        updateTotalStock(newTotal);
    }

    public void updateTotalStock(int newTotalStock) {
        int reserved = this.reservedStock != null ? this.reservedStock : 0;
        validateStockInvariant(newTotalStock, reserved);
        this.totalStock = newTotalStock;
    }

    public boolean hasVariants() {
        return this.variants != null && !this.variants.isEmpty();
    }

    public void recalculateParentStockFromVariants() {
        if (!hasVariants()) {
            return;
        }
        int sumTotal = 0;
        int sumReserved = 0;
        for (ProductVariant v : this.variants) {
            if (v.getTotalStock() != null) {
                sumTotal += v.getTotalStock();
            }
            if (v.getReservedStock() != null) {
                sumReserved += v.getReservedStock();
            }
        }
        this.totalStock = sumTotal;
        this.reservedStock = sumReserved;
        validateStockInvariant(this.totalStock, this.reservedStock);
    }

    public Optional<ProductVariant> findVariant(String variantSku) {
        if (!hasVariants() || variantSku == null || variantSku.isBlank()) {
            return Optional.empty();
        }
        String needle = variantSku.trim();
        for (ProductVariant v : this.variants) {
            if (v.getVariantSku() != null && v.getVariantSku().equalsIgnoreCase(needle)) {
                return Optional.of(v);
            }
        }
        return Optional.empty();
    }

    public void reserveVariantStock(String variantSku, int quantity) {
        if (hasVariants()) {
            ProductVariant variant = findVariant(variantSku)
                    .orElseGet(() -> {
                        if (this.variants.size() == 1) {
                            return this.variants.get(0);
                        }
                        throw new ResourceNotFoundException(
                                String.format("Variant '%s' not found on product '%s'", variantSku, this.sku)
                        );
                    });
            variant.reserveStock(quantity);
            recalculateParentStockFromVariants();
        } else {
            reserveStock(quantity);
        }
    }

    public void confirmVariantStock(String variantSku, int quantity) {
        if (hasVariants()) {
            ProductVariant variant = findVariant(variantSku)
                    .orElseGet(() -> {
                        if (this.variants.size() == 1) {
                            return this.variants.get(0);
                        }
                        throw new ResourceNotFoundException(
                                String.format("Variant '%s' not found on product '%s'", variantSku, this.sku)
                        );
                    });
            variant.confirmReservedStock(quantity);
            recalculateParentStockFromVariants();
        } else {
            confirmReservedStock(quantity);
        }
    }

    public void releaseVariantStock(String variantSku, int quantity) {
        if (hasVariants()) {
            ProductVariant variant = findVariant(variantSku)
                    .orElseGet(() -> {
                        if (this.variants.size() == 1) {
                            return this.variants.get(0);
                        }
                        throw new ResourceNotFoundException(
                                String.format("Variant '%s' not found on product '%s'", variantSku, this.sku)
                        );
                    });
            variant.releaseReservedStock(quantity);
            recalculateParentStockFromVariants();
        } else {
            releaseReservedStock(quantity);
        }
    }

    public void reserveStock(int quantity) {
        if (quantity <= 0) {
            throw new IllegalArgumentException("Reservation quantity must be > 0");
        }
        int total = this.totalStock != null ? this.totalStock : 0;
        int reserved = this.reservedStock != null ? this.reservedStock : 0;
        int available = total - reserved;
        if (available < quantity) {
            throw new InsufficientStockException(
                    String.format("Insufficient available stock for SKU '%s': requested=%d, available=%d",
                            this.sku, quantity, available)
            );
        }
        int newReserved = reserved + quantity;
        validateStockInvariant(total, newReserved);
        this.reservedStock = newReserved;
    }

    public void confirmReservedStock(int quantity) {
        if (quantity <= 0) {
            throw new IllegalArgumentException("Confirmation quantity must be > 0");
        }
        int total = this.totalStock != null ? this.totalStock : 0;
        int reserved = this.reservedStock != null ? this.reservedStock : 0;
        if (reserved < quantity) {
            throw new InsufficientStockException(
                    String.format("Reserved stock underflow for SKU '%s': reserved=%d, confirming=%d",
                            this.sku, reserved, quantity)
            );
        }
        int newTotal = total - quantity;
        int newReserved = reserved - quantity;
        validateStockInvariant(newTotal, newReserved);
        this.totalStock = newTotal;
        this.reservedStock = newReserved;
    }

    public void releaseReservedStock(int quantity) {
        if (quantity <= 0) {
            throw new IllegalArgumentException("Release quantity must be > 0");
        }
        int total = this.totalStock != null ? this.totalStock : 0;
        int reserved = this.reservedStock != null ? this.reservedStock : 0;
        int newReserved = Math.max(0, reserved - quantity);
        validateStockInvariant(total, newReserved);
        this.reservedStock = newReserved;
    }

    private static void validateStockInvariant(int total, int reserved) {
        if (total < 0) {
            throw new InsufficientStockException("Total stock cannot be negative: " + total);
        }
        if (reserved < 0) {
            throw new InsufficientStockException("Reserved stock cannot be negative: " + reserved);
        }
        if (total - reserved < 0) {
            throw new InsufficientStockException(
                    String.format("Available stock cannot drop below 0 (total_stock=%d, reserved_stock=%d)", total, reserved)
            );
        }
    }
}

package com.brlrlr.posbot.pos.model;

import com.brlrlr.posbot.common.exception.InsufficientStockException;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.util.LinkedHashMap;
import java.util.Map;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@JsonIgnoreProperties(ignoreUnknown = true)
public class ProductVariant implements Serializable {

    @JsonProperty("variantSku")
    private String variantSku;

    @Builder.Default
    @JsonProperty("attributes")
    private Map<String, String> attributes = new LinkedHashMap<>();

    @Builder.Default
    @JsonProperty("totalStock")
    private Integer totalStock = 0;

    @Builder.Default
    @JsonProperty("reservedStock")
    private Integer reservedStock = 0;

    @JsonProperty("variant_sku")
    public String getVariantSkuSnakeCase() {
        return variantSku;
    }

    @JsonProperty("variant_sku")
    public void setVariantSkuSnakeCase(String variantSku) {
        if (this.variantSku == null || this.variantSku.isBlank()) {
            this.variantSku = variantSku;
        }
    }

    @JsonProperty("total_stock")
    public Integer getTotalStockSnakeCase() {
        return totalStock;
    }

    @JsonProperty("total_stock")
    public void setTotalStockSnakeCase(Integer totalStock) {
        if (totalStock != null) {
            this.totalStock = totalStock;
        }
    }

    @JsonProperty("reserved_stock")
    public Integer getReservedStockSnakeCase() {
        return reservedStock;
    }

    @JsonProperty("reserved_stock")
    public void setReservedStockSnakeCase(Integer reservedStock) {
        if (reservedStock != null) {
            this.reservedStock = reservedStock;
        }
    }

    @JsonProperty("available_stock")
    public Integer getAvailableStockSnakeCase() {
        return getAvailableStock();
    }

    public int getAvailableStock() {
        int total = this.totalStock != null ? this.totalStock : 0;
        int reserved = this.reservedStock != null ? this.reservedStock : 0;
        return total - reserved;
    }

    public void reserveStock(int quantity) {
        if (quantity <= 0) {
            throw new IllegalArgumentException("Reservation quantity must be > 0");
        }
        int available = getAvailableStock();
        if (available < quantity) {
            throw new InsufficientStockException(
                    String.format("Insufficient available stock for variant '%s': requested=%d, available=%d",
                            this.variantSku, quantity, available)
            );
        }
        this.reservedStock = (this.reservedStock != null ? this.reservedStock : 0) + quantity;
        validateInvariant();
    }

    public void confirmReservedStock(int quantity) {
        if (quantity <= 0) {
            throw new IllegalArgumentException("Confirmation quantity must be > 0");
        }
        int reserved = this.reservedStock != null ? this.reservedStock : 0;
        if (reserved < quantity) {
            throw new InsufficientStockException(
                    String.format("Reserved stock underflow for variant '%s': reserved=%d, confirming=%d",
                            this.variantSku, reserved, quantity)
            );
        }
        int total = this.totalStock != null ? this.totalStock : 0;
        this.totalStock = total - quantity;
        this.reservedStock = reserved - quantity;
        validateInvariant();
    }

    public void releaseReservedStock(int quantity) {
        if (quantity <= 0) {
            throw new IllegalArgumentException("Release quantity must be > 0");
        }
        int reserved = this.reservedStock != null ? this.reservedStock : 0;
        this.reservedStock = Math.max(0, reserved - quantity);
        validateInvariant();
    }

    public void validateInvariant() {
        int total = this.totalStock != null ? this.totalStock : 0;
        int reserved = this.reservedStock != null ? this.reservedStock : 0;
        if (total < 0) {
            throw new InsufficientStockException("Total stock for variant cannot be negative: " + total);
        }
        if (reserved < 0) {
            throw new InsufficientStockException("Reserved stock for variant cannot be negative: " + reserved);
        }
        if (total - reserved < 0) {
            throw new InsufficientStockException(
                    String.format("Available stock cannot drop below 0 for variant '%s' (total_stock=%d, reserved_stock=%d)",
                            this.variantSku, total, reserved)
            );
        }
    }
}


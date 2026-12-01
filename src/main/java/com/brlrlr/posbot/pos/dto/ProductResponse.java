package com.brlrlr.posbot.pos.dto;

import com.brlrlr.posbot.pos.entity.Product;
import com.brlrlr.posbot.pos.model.ProductVariant;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ProductResponse {

    private UUID id;
    private UUID tenantId;
    private String sku;
    private String name;
    private String category;
    private Map<String, String> variantAttributes;
    @Builder.Default
    private List<ProductVariant> variants = new ArrayList<>();
    private BigDecimal price;
    private String currency;
    private Integer totalStock;
    private Integer reservedStock;
    private Integer availableStock;
    private Boolean isActive;
    private Long version;

    @JsonProperty("variant_attributes")
    public Map<String, String> getVariantAttributesSnakeCase() {
        return variantAttributes != null ? variantAttributes : Map.of();
    }

    @JsonProperty("total_stock")
    public Integer getTotalStockSnakeCase() {
        return totalStock;
    }

    @JsonProperty("reserved_stock")
    public Integer getReservedStockSnakeCase() {
        return reservedStock;
    }

    @JsonProperty("available_stock")
    public Integer getAvailableStockSnakeCase() {
        return availableStock;
    }

    public static ProductResponse fromEntity(Product product, String currency) {
        return ProductResponse.builder()
                .id(product.getId())
                .tenantId(product.getTenantId())
                .sku(product.getSku())
                .name(product.getName())
                .category(product.getCategory())
                .variantAttributes(product.getVariantAttributes() != null
                        ? new LinkedHashMap<>(product.getVariantAttributes())
                        : Map.of())
                .variants(product.getVariants() != null
                        ? new ArrayList<>(product.getVariants())
                        : List.of())
                .price(product.getPrice())
                .currency(currency != null ? currency : "MMK")
                .totalStock(product.getTotalStock())
                .reservedStock(product.getReservedStock())
                .availableStock(product.getAvailableStock())
                .isActive(product.getIsActive())
                .version(product.getVersion())
                .build();
    }
}


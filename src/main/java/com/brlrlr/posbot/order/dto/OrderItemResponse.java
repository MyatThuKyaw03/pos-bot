package com.brlrlr.posbot.order.dto;

import com.brlrlr.posbot.order.entity.OrderItem;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class OrderItemResponse {

    private UUID id;
    private UUID productId;
    private String sku;
    private String variantSku;
    private Map<String, String> variantAttributes;
    private Integer quantity;
    private BigDecimal unitPrice;
    private BigDecimal subtotal;

    @JsonProperty("variant_sku")
    public String getVariantSkuSnakeCase() {
        return variantSku;
    }

    @JsonProperty("variant_attributes")
    public Map<String, String> getVariantAttributesSnakeCase() {
        return variantAttributes != null ? variantAttributes : Map.of();
    }

    public static OrderItemResponse fromEntity(OrderItem item) {
        return OrderItemResponse.builder()
                .id(item.getId())
                .productId(item.getProductId())
                .sku(item.getSku())
                .variantSku(item.getVariantSku())
                .variantAttributes(item.getVariantAttributes() != null
                        ? new LinkedHashMap<>(item.getVariantAttributes())
                        : Map.of())
                .quantity(item.getQuantity())
                .unitPrice(item.getUnitPrice())
                .subtotal(item.getSubtotal())
                .build();
    }
}


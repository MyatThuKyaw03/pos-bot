package com.brlrlr.posbot.order.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.Map;
import java.util.UUID;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class OrderItemRequest {

    private UUID productId;

    private String sku;

    private String variantSku;

    private Map<String, String> variantAttributes;

    @JsonProperty("variant_sku")
    public void setVariantSkuSnakeCase(String variantSku) {
        if (this.variantSku == null || this.variantSku.isBlank()) {
            this.variantSku = variantSku;
        }
    }

    @JsonProperty("variant_attributes")
    public void setVariantAttributesSnakeCase(Map<String, String> variantAttributes) {
        if (this.variantAttributes == null || this.variantAttributes.isEmpty()) {
            this.variantAttributes = variantAttributes;
        }
    }

    @NotNull(message = "Quantity is required")
    @Min(value = 1, message = "Quantity must be at least 1")
    private Integer quantity;
}


package com.brlrlr.posbot.bot.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.Map;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SkuQtyPair {

    private String sku;
    private String variantSku;
    private Map<String, String> variantAttributes;
    private Integer quantity;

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

    @JsonProperty("variant_attributes")
    public Map<String, String> getVariantAttributesSnakeCase() {
        return variantAttributes;
    }

    @JsonProperty("variant_attributes")
    public void setVariantAttributesSnakeCase(Map<String, String> variantAttributes) {
        if (this.variantAttributes == null || this.variantAttributes.isEmpty()) {
            this.variantAttributes = variantAttributes;
        }
    }
}


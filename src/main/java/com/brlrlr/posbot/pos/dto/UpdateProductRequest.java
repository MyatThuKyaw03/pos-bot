package com.brlrlr.posbot.pos.dto;

import com.brlrlr.posbot.pos.model.ProductVariant;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class UpdateProductRequest {

    private UUID tenantId;

    @Size(max = 255, message = "Product name must be at most 255 characters")
    private String name;

    @Size(max = 64, message = "Category must be at most 64 characters")
    private String category;

    private Map<String, String> variantAttributes;

    private List<ProductVariant> variants;

    @DecimalMin(value = "0.00", inclusive = true, message = "Price must be >= 0")
    private BigDecimal price;

    /**
     * Relative stock delta (e.g., +20 to restock, -5 to reduce stock).
     */
    private Integer stockDelta;

    /**
     * Absolute total stock override. Mutually exclusive with stockDelta.
     */
    @Min(value = 0, message = "Total stock must be >= 0")
    private Integer totalStock;

    private Boolean isActive;

    /**
     * Optional expected version for optimistic locking verification.
     */
    private Long version;
}


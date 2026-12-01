package com.brlrlr.posbot.bot.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.util.UUID;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PendingVariantState implements Serializable {

    private UUID productId;
    private String productSku;
    private String productName;

    private String level1AttributeName;
    private String selectedLevel1Value;

    private String level2AttributeName;
    private Integer pendingQuantity;

    private boolean burmese;
}


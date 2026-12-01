package com.brlrlr.posbot.bot.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PendingCheckoutState {

    public enum CheckoutStep {
        IDLE,
        AWAITING_NAME,
        AWAITING_PHONE,
        AWAITING_ADDRESS
    }

    private CheckoutStep step;
    private List<SkuQtyPair> items;
    private String customerName;
    private String customerPhone;
    private String customerAddress;
    private boolean burmese;
}


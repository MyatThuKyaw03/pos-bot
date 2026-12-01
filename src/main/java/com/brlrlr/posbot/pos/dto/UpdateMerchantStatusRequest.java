package com.brlrlr.posbot.pos.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class UpdateMerchantStatusRequest {

    private Boolean isActive;

    private String subscriptionStatus;
}


package com.brlrlr.posbot.security.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.OffsetDateTime;
import java.util.UUID;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class MerchantLoginResponse {

    private String sessionToken;
    private UUID tenantId;
    private String merchantName;
    private String currency;
    private String subscriptionStatus;
    private String subscriptionTier;
    private OffsetDateTime expiresAt;
}


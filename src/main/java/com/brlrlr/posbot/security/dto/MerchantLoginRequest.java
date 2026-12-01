package com.brlrlr.posbot.security.dto;

import com.fasterxml.jackson.annotation.JsonAlias;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.UUID;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class MerchantLoginRequest {

    @JsonAlias({"tenantId", "tenant_id", "tenant_uuid"})
    private UUID tenantUuid;

    private String pinOrPassword;
}


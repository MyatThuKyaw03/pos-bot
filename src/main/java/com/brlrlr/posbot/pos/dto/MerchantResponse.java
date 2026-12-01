package com.brlrlr.posbot.pos.dto;

import com.brlrlr.posbot.pos.entity.Merchant;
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
public class MerchantResponse {

    private UUID id;
    private String name;
    private String telegramBotToken;
    private Boolean hasBotToken;
    private String maskedBotToken;
    private String currency;
    private Boolean isActive;
    private String subscriptionStatus;
    private String subscriptionTier;
    private OffsetDateTime createdAt;

    public static MerchantResponse fromEntity(Merchant merchant) {
        boolean active = !Boolean.FALSE.equals(merchant.getIsActive());
        String rawToken = merchant.getTelegramBotToken();
        boolean hasToken = rawToken != null && !rawToken.trim().isEmpty();
        return MerchantResponse.builder()
                .id(merchant.getId())
                .name(merchant.getName())
                .telegramBotToken(rawToken)
                .hasBotToken(hasToken)
                .maskedBotToken(maskToken(rawToken))
                .currency(merchant.getCurrency())
                .isActive(active)
                .subscriptionStatus(active ? "ACTIVE" : "SUSPENDED")
                .subscriptionTier(merchant.getSubscriptionTier() != null ? merchant.getSubscriptionTier() : "GROWTH")
                .createdAt(merchant.getCreatedAt())
                .build();
    }

    private static String maskToken(String token) {
        if (token == null || token.trim().isEmpty()) {
            return null;
        }
        String trimmed = token.trim();
        if (trimmed.length() <= 10) {
            return "••••••••";
        }
        return trimmed.substring(0, 5) + "••••••••••••" + trimmed.substring(trimmed.length() - 4);
    }
}

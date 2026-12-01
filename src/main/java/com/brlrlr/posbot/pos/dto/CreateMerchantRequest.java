package com.brlrlr.posbot.pos.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class CreateMerchantRequest {

    @NotBlank(message = "Merchant name is required")
    @Size(max = 255, message = "Merchant name must be at most 255 characters")
    private String name;

    @Size(max = 255, message = "Telegram bot token must be at most 255 characters")
    private String telegramBotToken;

    @Size(max = 10, message = "Currency must be at most 10 characters")
    private String currency;

    @Size(max = 50, message = "Subscription tier must be at most 50 characters")
    private String subscriptionTier;

    private Boolean isActive;
}

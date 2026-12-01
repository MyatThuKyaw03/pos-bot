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
public class UpdateMerchantTokenRequest {

    @NotBlank(message = "Telegram bot token is required")
    @Size(max = 255, message = "Telegram bot token must be at most 255 characters")
    private String telegramBotToken;
}


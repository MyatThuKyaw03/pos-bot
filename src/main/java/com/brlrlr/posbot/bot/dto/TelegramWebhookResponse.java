package com.brlrlr.posbot.bot.dto;

import com.fasterxml.jackson.annotation.JsonIgnore;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class TelegramWebhookResponse {

    private UUID tenantId;
    private String chatId;
    private String customerName;
    private String replyText;
    private List<String> executedTools;

    /** Server-side only: Order Slip PNG to push to the buyer via Telegram sendPhoto after the text reply. */
    @JsonIgnore
    private Path slipImagePath;

    /** Server-side only: caption for the sendPhoto message. */
    @JsonIgnore
    private String slipCaption;
}


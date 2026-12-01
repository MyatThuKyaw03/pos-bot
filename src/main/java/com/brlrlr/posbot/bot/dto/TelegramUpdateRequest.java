package com.brlrlr.posbot.bot.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@JsonIgnoreProperties(ignoreUnknown = true)
public class TelegramUpdateRequest {

    @JsonProperty("update_id")
    private Long updateId;

    private TelegramMessage message;

    // Convenience flat fields for direct webhook testing
    private String chatId;
    private String customerName;
    private String text;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class TelegramMessage {

        @JsonProperty("message_id")
        private Long messageId;

        private TelegramChat chat;
        private TelegramUser from;
        private String text;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class TelegramChat {
        private Long id;
        private String type;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class TelegramUser {
        private Long id;

        @JsonProperty("first_name")
        private String firstName;

        @JsonProperty("last_name")
        private String lastName;

        private String username;
    }

    public String resolveChatId() {
        if (chatId != null && !chatId.isBlank()) {
            return chatId.trim();
        }
        if (message != null && message.getChat() != null && message.getChat().getId() != null) {
            return String.valueOf(message.getChat().getId());
        }
        return "anonymous-chat";
    }

    public String resolveCustomerName() {
        if (customerName != null && !customerName.isBlank()) {
            return customerName.trim();
        }
        if (message != null && message.getFrom() != null) {
            TelegramUser from = message.getFrom();
            String first = from.getFirstName() != null ? from.getFirstName().trim() : "";
            String last = from.getLastName() != null ? from.getLastName().trim() : "";
            String full = (first + " " + last).trim();
            if (!full.isEmpty()) {
                return full;
            }
            if (from.getUsername() != null && !from.getUsername().isBlank()) {
                return from.getUsername().trim();
            }
        }
        return "Telegram Buyer";
    }

    public String resolveText() {
        if (text != null && !text.isBlank()) {
            return text.trim();
        }
        if (message != null && message.getText() != null && !message.getText().isBlank()) {
            return message.getText().trim();
        }
        return "";
    }
}


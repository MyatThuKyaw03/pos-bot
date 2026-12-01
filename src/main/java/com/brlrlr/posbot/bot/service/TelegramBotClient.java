package com.brlrlr.posbot.bot.service;

import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

@Slf4j
@Component
public class TelegramBotClient {

    @Getter
    private final RestClient restClient;

    @Getter
    private final boolean sendEnabled;

    @Autowired
    public TelegramBotClient(
            @Value("${app.telegram.send-enabled:${posbot.telegram.send-enabled:true}}") boolean sendEnabled,
            @Value("${app.telegram.base-url:${posbot.telegram.base-url:https://api.telegram.org}}") String baseUrl
    ) {
        this(RestClient.builder().baseUrl(baseUrl).build(), sendEnabled);
    }

    public TelegramBotClient(RestClient restClient, boolean sendEnabled) {
        this.restClient = restClient;
        this.sendEnabled = sendEnabled;
    }

    public void sendMessageIfEnabled(String botToken, String chatId, String text) {
        sendMessageIfEnabled(botToken, chatId, text, null);
    }

    public void sendMessageIfEnabled(String botToken, String chatId, String text, String parseMode) {
        if (!sendEnabled || botToken == null || botToken.isBlank() || chatId == null || chatId.isBlank()
                || text == null || text.isBlank()) {
            return;
        }
        String trimmedToken = botToken.trim();
        try {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("chat_id", chatId);
            payload.put("text", text);
            if (parseMode != null && !parseMode.isBlank()) {
                payload.put("parse_mode", parseMode.trim());
            }

            postSendMessage(trimmedToken, payload);
        } catch (HttpClientErrorException.BadRequest badReqEx) {
            if (parseMode != null && !parseMode.isBlank()) {
                log.warn("Telegram rejected parse_mode='{}' for chat {} ({}); retrying plain text without parse_mode",
                        parseMode, chatId, badReqEx.getMessage());
                try {
                    Map<String, Object> fallbackPayload = new LinkedHashMap<>();
                    fallbackPayload.put("chat_id", chatId);
                    fallbackPayload.put("text", text);
                    postSendMessage(trimmedToken, fallbackPayload);
                } catch (Exception retryEx) {
                    log.warn("Failed to send plain-text Telegram reply to chat {} on retry: {}",
                            chatId, retryEx.getMessage());
                }
            } else {
                log.warn("Failed to send Telegram reply to chat {}: {}", chatId, badReqEx.getMessage());
            }
        } catch (Exception ex) {
            log.warn("Failed to send Telegram reply to chat {}: {}", chatId, ex.getMessage());
        }
    }

    private void postSendMessage(String trimmedToken, Map<String, Object> payload) {
        restClient.post()
                .uri("/bot" + trimmedToken + "/sendMessage")
                .contentType(MediaType.APPLICATION_JSON)
                .body(payload)
                .retrieve()
                .toBodilessEntity();
    }

    /**
     * Posts a PNG/JPEG image as {@code multipart/form-data} to Telegram's {@code sendPhoto} endpoint.
     *
     * @throws IllegalArgumentException if the image file does not exist
     * @throws org.springframework.web.client.RestClientException if Telegram rejects the request
     */
    public void sendPhoto(String botToken, String chatId, Path imagePath, String caption) {
        if (botToken == null || botToken.isBlank()) {
            throw new IllegalArgumentException("Telegram bot token is required");
        }
        if (chatId == null || chatId.isBlank()) {
            throw new IllegalArgumentException("Telegram chat id is required");
        }
        if (imagePath == null || !Files.isRegularFile(imagePath)) {
            throw new IllegalArgumentException("Image file does not exist: " + imagePath);
        }

        MultiValueMap<String, Object> form = new LinkedMultiValueMap<>();
        form.add("chat_id", chatId);
        if (caption != null && !caption.isBlank()) {
            // Telegram caps photo captions at 1024 characters
            form.add("caption", caption.length() > 1024 ? caption.substring(0, 1021) + "..." : caption);
        }
        form.add("photo", new FileSystemResource(imagePath));

        restClient.post()
                .uri("/bot" + botToken.trim() + "/sendPhoto")
                .contentType(MediaType.MULTIPART_FORM_DATA)
                .body(form)
                .retrieve()
                .toBodilessEntity();
    }

    /**
     * Fire-and-forget variant of {@link #sendPhoto}: honours {@code app.telegram.send-enabled} and never throws,
     * so a Telegram outage cannot break order processing.
     *
     * @return true if Telegram accepted the photo
     */
    public boolean sendPhotoIfEnabled(String botToken, String chatId, Path imagePath, String caption) {
        if (!sendEnabled || botToken == null || botToken.isBlank() || chatId == null || chatId.isBlank()
                || imagePath == null) {
            return false;
        }
        try {
            sendPhoto(botToken, chatId, imagePath, caption);
            return true;
        } catch (Exception ex) {
            log.warn("Failed to send Telegram photo to chat {}: {}", chatId, ex.getMessage());
            return false;
        }
    }
}

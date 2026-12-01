package com.brlrlr.posbot.bot.controller;

import com.brlrlr.posbot.bot.dto.TelegramUpdateRequest;
import com.brlrlr.posbot.bot.dto.TelegramWebhookResponse;
import com.brlrlr.posbot.bot.service.GeminiAgentService;
import com.brlrlr.posbot.bot.service.TelegramBotClient;
import com.brlrlr.posbot.common.ApiResponse;
import com.brlrlr.posbot.common.exception.UnauthorizedException;
import com.brlrlr.posbot.pos.entity.Merchant;
import com.brlrlr.posbot.pos.service.MerchantService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Slf4j
@RestController
@RequestMapping("/api/v1/webhooks/telegram")
public class TelegramWebhookController {

    private static final int MAX_DEDUP_UPDATES = 2000;

    private final GeminiAgentService geminiAgentService;
    private final MerchantService merchantService;
    private final TelegramBotClient telegramBotClient;
    private final String expectedSecretToken;

    private final Set<String> processedUpdateIds = Collections.synchronizedSet(
            Collections.newSetFromMap(new LinkedHashMap<String, Boolean>() {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Boolean> eldest) {
                    return size() > MAX_DEDUP_UPDATES;
                }
            }));

    public TelegramWebhookController(
            GeminiAgentService geminiAgentService,
            MerchantService merchantService,
            TelegramBotClient telegramBotClient,
            @Value("${app.telegram.webhook-secret-token:${posbot.telegram.secret-token:${TELEGRAM_WEBHOOK_SECRET:}}}") String expectedSecretToken) {
        this.geminiAgentService = geminiAgentService;
        this.merchantService = merchantService;
        this.telegramBotClient = telegramBotClient;
        this.expectedSecretToken = expectedSecretToken != null ? expectedSecretToken.trim() : "";
    }

    @PostMapping("/{tenantId}")
    public ResponseEntity<ApiResponse<TelegramWebhookResponse>> receiveTelegramUpdate(
            @PathVariable UUID tenantId,
            @RequestHeader(value = "X-Telegram-Bot-Api-Secret-Token", required = false) String secretToken,
            @RequestBody TelegramUpdateRequest updateRequest) {
        validateSecretTokenIfConfigured(secretToken);

        String chatId = updateRequest.resolveChatId();
        String customerName = updateRequest.resolveCustomerName();

        if (updateRequest.getUpdateId() != null) {
            String dedupKey = tenantId + ":" + updateRequest.getUpdateId();
            if (!processedUpdateIds.add(dedupKey)) {
                log.info("TelegramWebhook duplicate update_id={} ignored for tenantId={}",
                        updateRequest.getUpdateId(), tenantId);
                return ResponseEntity.ok(ApiResponse.ok("Duplicate update ignored",
                        TelegramWebhookResponse.builder()
                                .tenantId(tenantId)
                                .chatId(chatId)
                                .customerName(customerName)
                                .replyText("")
                                .executedTools(List.of())
                                .build()));
            }
        }

        String text = updateRequest.resolveText();
        if (text.isBlank()) {
            throw new IllegalArgumentException("Message text cannot be empty");
        }

        log.info("TelegramWebhook received: tenantId={}, chatId={}, customerName='{}', buyerText='{}'",
                tenantId, chatId, customerName, text);

        Merchant merchant = merchantService.getMerchantEntity(tenantId);
        if (Boolean.FALSE.equals(merchant.getIsActive())) {
            throw new UnauthorizedException("Merchant account is suspended");
        }
        TelegramWebhookResponse botResponse = geminiAgentService.handleBuyerMessage(
                tenantId,
                chatId,
                customerName,
                text);

        log.info("TelegramWebhook completed: tenantId={}, chatId={}, executedTools={}, replyLength={}",
                tenantId, chatId, botResponse.getExecutedTools(),
                botResponse.getReplyText() != null ? botResponse.getReplyText().length() : 0);

        telegramBotClient.sendMessageIfEnabled(
                merchant.getTelegramBotToken(),
                chatId,
                botResponse.getReplyText());

        // Checkout finished: push the visual Order Slip PNG straight into the buyer's
        // chat
        if (botResponse.getSlipImagePath() != null) {
            telegramBotClient.sendPhotoIfEnabled(
                    merchant.getTelegramBotToken(),
                    chatId,
                    botResponse.getSlipImagePath(),
                    botResponse.getSlipCaption());
        }

        return ResponseEntity.ok(ApiResponse.ok(botResponse));
    }

    private void validateSecretTokenIfConfigured(String providedSecretToken) {
        if (expectedSecretToken.isEmpty()) {
            return;
        }
        if (providedSecretToken == null || !MessageDigest.isEqual(
                expectedSecretToken.getBytes(StandardCharsets.UTF_8),
                providedSecretToken.trim().getBytes(StandardCharsets.UTF_8))) {
            throw new UnauthorizedException("Invalid or missing X-Telegram-Bot-Api-Secret-Token header");
        }
    }
}

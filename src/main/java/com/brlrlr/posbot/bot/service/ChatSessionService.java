package com.brlrlr.posbot.bot.service;

import com.brlrlr.posbot.bot.dto.PendingCheckoutState;
import com.brlrlr.posbot.bot.dto.PendingVariantState;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

@Slf4j
@Service
@RequiredArgsConstructor
public class ChatSessionService {

    private static final Duration SESSION_TTL = Duration.ofMinutes(30);
    private static final int MAX_HISTORY_MESSAGES = 10;

    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;

    private final Map<String, List<Map<String, Object>>> fallbackMemoryStore = new ConcurrentHashMap<>();
    private final Map<String, PendingCheckoutState> fallbackCheckoutStore = new ConcurrentHashMap<>();
    private final Map<String, PendingVariantState> fallbackVariantStore = new ConcurrentHashMap<>();

    public PendingCheckoutState.CheckoutStep getConversationState(UUID tenantId, String chatId) {
        return getPendingCheckout(tenantId, chatId)
                .map(PendingCheckoutState::getStep)
                .orElse(PendingCheckoutState.CheckoutStep.IDLE);
    }

    public Optional<PendingCheckoutState> getPendingCheckout(UUID tenantId, String chatId) {
        String key = buildCheckoutKey(tenantId, chatId);
        try {
            String raw = redisTemplate.opsForValue().get(key);
            if (raw != null && !raw.isBlank()) {
                PendingCheckoutState loaded = objectMapper.readValue(raw, PendingCheckoutState.class);
                if (loaded != null && loaded.getStep() != null
                        && loaded.getStep() != PendingCheckoutState.CheckoutStep.IDLE) {
                    return Optional.of(loaded);
                }
                return Optional.empty();
            }
        } catch (Exception ex) {
            log.debug("Redis unavailable for checkout key {}, using in-memory fallback", key);
        }
        PendingCheckoutState fallback = fallbackCheckoutStore.get(key);
        if (fallback != null && fallback.getStep() != null
                && fallback.getStep() != PendingCheckoutState.CheckoutStep.IDLE) {
            return Optional.of(fallback);
        }
        return Optional.empty();
    }

    public void savePendingCheckout(UUID tenantId, String chatId, PendingCheckoutState state) {
        String key = buildCheckoutKey(tenantId, chatId);
        fallbackCheckoutStore.put(key, state);
        try {
            String serialized = objectMapper.writeValueAsString(state);
            redisTemplate.opsForValue().set(key, serialized, SESSION_TTL);
        } catch (Exception ex) {
            log.debug("Redis unavailable when saving checkout key {}, kept in-memory fallback", key);
        }
    }

    public void clearPendingCheckout(UUID tenantId, String chatId) {
        String key = buildCheckoutKey(tenantId, chatId);
        fallbackCheckoutStore.remove(key);
        try {
            redisTemplate.delete(key);
        } catch (Exception ex) {
            log.debug("Redis unavailable when deleting checkout key {}, removed from in-memory fallback", key);
        }
        clearPendingVariant(tenantId, chatId);
    }

    public Optional<PendingVariantState> getPendingVariant(UUID tenantId, String chatId) {
        String key = buildVariantKey(tenantId, chatId);
        try {
            String raw = redisTemplate.opsForValue().get(key);
            if (raw != null && !raw.isBlank()) {
                PendingVariantState loaded = objectMapper.readValue(raw, PendingVariantState.class);
                if (loaded != null && loaded.getProductId() != null) {
                    return Optional.of(loaded);
                }
                return Optional.empty();
            }
        } catch (Exception ex) {
            log.debug("Redis unavailable for variant key {}, using in-memory fallback", key);
        }
        PendingVariantState fallback = fallbackVariantStore.get(key);
        if (fallback != null && fallback.getProductId() != null) {
            return Optional.of(fallback);
        }
        return Optional.empty();
    }

    public void savePendingVariant(UUID tenantId, String chatId, PendingVariantState state) {
        String key = buildVariantKey(tenantId, chatId);
        fallbackVariantStore.put(key, state);
        try {
            String serialized = objectMapper.writeValueAsString(state);
            redisTemplate.opsForValue().set(key, serialized, SESSION_TTL);
        } catch (Exception ex) {
            log.debug("Redis unavailable when saving variant key {}, kept in-memory fallback", key);
        }
    }

    public void clearPendingVariant(UUID tenantId, String chatId) {
        String key = buildVariantKey(tenantId, chatId);
        fallbackVariantStore.remove(key);
        try {
            redisTemplate.delete(key);
        } catch (Exception ex) {
            log.debug("Redis unavailable when deleting variant key {}, removed from in-memory fallback", key);
        }
    }

    public List<Map<String, Object>> getHistory(UUID tenantId, String chatId) {
        String key = buildKey(tenantId, chatId);
        try {
            String raw = redisTemplate.opsForValue().get(key);
            if (raw != null && !raw.isBlank()) {
                List<Map<String, Object>> loaded = objectMapper.readValue(
                        raw,
                        new TypeReference<List<Map<String, Object>>>() {
                        });
                return sanitizeTextOnlyTurns(loaded);
            }
        } catch (Exception ex) {
            log.debug("Redis unavailable for session key {}, using in-memory fallback", key);
        }
        return sanitizeTextOnlyTurns(fallbackMemoryStore.getOrDefault(key, List.of()));
    }

    public void saveHistory(UUID tenantId, String chatId, List<Map<String, Object>> contents) {
        String key = buildKey(tenantId, chatId);
        List<Map<String, Object>> textOnly = sanitizeTextOnlyTurns(contents);
        List<Map<String, Object>> trimmed = textOnly.size() > MAX_HISTORY_MESSAGES
                ? new ArrayList<>(textOnly.subList(textOnly.size() - MAX_HISTORY_MESSAGES, textOnly.size()))
                : new ArrayList<>(textOnly);

        fallbackMemoryStore.put(key, trimmed);
        try {
            String serialized = objectMapper.writeValueAsString(trimmed);
            redisTemplate.opsForValue().set(key, serialized, SESSION_TTL);
        } catch (Exception ex) {
            log.debug("Redis unavailable when saving session key {}, kept in-memory fallback", key);
        }
    }

    /**
     * Keep only pure user/model text turns in persistent session history so
     * synthetic or stale functionCall/functionResponse parts without
     * thought_signature
     * never pollute future Gemini API turns.
     */
    private List<Map<String, Object>> sanitizeTextOnlyTurns(List<Map<String, Object>> rawTurns) {
        List<Map<String, Object>> clean = new ArrayList<>();
        if (rawTurns == null) {
            return clean;
        }
        for (Map<String, Object> turn : rawTurns) {
            if (turn == null) {
                continue;
            }
            String role = String.valueOf(turn.getOrDefault("role", "user"));
            Object partsObj = turn.get("parts");
            if (!(partsObj instanceof List<?> partsList)) {
                continue;
            }
            List<Map<String, Object>> textParts = new ArrayList<>();
            for (Object partObj : partsList) {
                if (partObj instanceof Map<?, ?> partMap) {
                    if (partMap.containsKey("functionCall") || partMap.containsKey("functionResponse")) {
                        continue;
                    }
                    Object textVal = partMap.get("text");
                    if (textVal != null && !String.valueOf(textVal).isBlank()) {
                        textParts.add(Map.of("text", String.valueOf(textVal)));
                    }
                }
            }
            if (!textParts.isEmpty()) {
                clean.add(Map.of(
                        "role", role,
                        "parts", textParts));
            }
        }
        return clean;
    }

    private String buildKey(UUID tenantId, String chatId) {
        return String.format("posbot:chat:%s:%s", tenantId, chatId);
    }

    private String buildCheckoutKey(UUID tenantId, String chatId) {
        return String.format("posbot:checkout:%s:%s", tenantId, chatId);
    }

    private String buildVariantKey(UUID tenantId, String chatId) {
        return String.format("posbot:variant:%s:%s", tenantId, chatId);
    }
}

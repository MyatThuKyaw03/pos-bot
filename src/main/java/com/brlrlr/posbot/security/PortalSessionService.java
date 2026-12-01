package com.brlrlr.posbot.security;

import com.brlrlr.posbot.common.exception.ResourceNotFoundException;
import com.brlrlr.posbot.common.exception.UnauthorizedException;
import com.brlrlr.posbot.pos.entity.Merchant;
import com.brlrlr.posbot.pos.service.MerchantService;
import com.brlrlr.posbot.security.dto.AdminLoginResponse;
import com.brlrlr.posbot.security.dto.MerchantLoginRequest;
import com.brlrlr.posbot.security.dto.MerchantLoginResponse;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.Base64;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

@Slf4j
@Service
public class PortalSessionService {

    public static final String MERCHANT_SESSION_COOKIE = "POS_MERCHANT_SESSION";
    public static final String MERCHANT_SESSION_HEADER = "X-Merchant-Session-Token";

    public static final String ADMIN_SESSION_COOKIE = "POS_ADMIN_SESSION";
    public static final String ADMIN_SESSION_HEADER = "X-Admin-Session-Token";
    public static final String ADMIN_MASTER_KEY_HEADER = "X-Admin-Master-Key";

    public static final Duration SESSION_TTL = Duration.ofHours(12);

    private final MerchantService merchantService;
    private final String adminMasterKey;
    private final String merchantAccessPin;
    private final SecureRandom secureRandom = new SecureRandom();

    private final Map<String, MerchantLoginResponse> merchantSessions = new ConcurrentHashMap<>();
    private final Map<String, AdminLoginResponse> adminSessions = new ConcurrentHashMap<>();

    public PortalSessionService(
            MerchantService merchantService,
            @Value("${app.admin.master-key:posbot-super-admin-master-key}") String adminMasterKey,
            @Value("${app.merchant.access-pin:}") String merchantAccessPin
    ) {
        this.merchantService = merchantService;
        this.adminMasterKey = adminMasterKey != null ? adminMasterKey.trim() : "";
        this.merchantAccessPin = merchantAccessPin != null ? merchantAccessPin.trim() : "";
    }

    public MerchantLoginResponse loginMerchant(MerchantLoginRequest request) {
        if (request == null || request.getTenantUuid() == null) {
            throw new IllegalArgumentException("Merchant tenantUuid is required");
        }

        UUID tenantId = request.getTenantUuid();
        Merchant merchant;
        try {
            merchant = merchantService.getMerchantEntity(tenantId);
        } catch (ResourceNotFoundException ex) {
            throw new UnauthorizedException("Invalid merchant tenant UUID");
        }

        if (Boolean.FALSE.equals(merchant.getIsActive())) {
            throw new UnauthorizedException("Merchant account is suspended. Please contact your service provider.");
        }

        if (!merchantAccessPin.isEmpty()) {
            String providedPin = request.getPinOrPassword() != null ? request.getPinOrPassword().trim() : "";
            if (providedPin.isEmpty() || !constantTimeEquals(merchantAccessPin, providedPin)) {
                throw new UnauthorizedException("Invalid merchant PIN or password");
            }
        }

        String token = generateSecureToken();
        OffsetDateTime expiresAt = OffsetDateTime.now().plus(SESSION_TTL);

        MerchantLoginResponse session = MerchantLoginResponse.builder()
                .sessionToken(token)
                .tenantId(merchant.getId())
                .merchantName(merchant.getName())
                .currency(merchant.getCurrency() != null ? merchant.getCurrency() : "MMK")
                .subscriptionStatus("ACTIVE")
                .subscriptionTier(merchant.getSubscriptionTier() != null ? merchant.getSubscriptionTier() : "GROWTH")
                .expiresAt(expiresAt)
                .build();

        merchantSessions.put(token, session);
        log.info("Merchant login succeeded: tenantId={}, name='{}'", merchant.getId(), merchant.getName());
        return session;
    }

    public AdminLoginResponse loginAdmin(String providedKey) {
        if (!isValidAdminMasterKey(providedKey)) {
            throw new UnauthorizedException("Invalid Admin Master Key");
        }

        String token = generateSecureToken();
        OffsetDateTime expiresAt = OffsetDateTime.now().plus(SESSION_TTL);

        AdminLoginResponse session = AdminLoginResponse.builder()
                .sessionToken(token)
                .role("SUPER_ADMIN")
                .expiresAt(expiresAt)
                .build();

        adminSessions.put(token, session);
        log.info("Super-Admin login succeeded");
        return session;
    }

    public Optional<MerchantLoginResponse> resolveActiveMerchantSession(HttpServletRequest request) {
        String token = extractToken(request, MERCHANT_SESSION_HEADER, MERCHANT_SESSION_COOKIE);
        if (token == null || token.isBlank()) {
            return Optional.empty();
        }

        MerchantLoginResponse session = merchantSessions.get(token);
        if (session == null) {
            return Optional.empty();
        }
        if (session.getExpiresAt().isBefore(OffsetDateTime.now())) {
            merchantSessions.remove(token);
            return Optional.empty();
        }

        try {
            Merchant merchant = merchantService.getMerchantEntity(session.getTenantId());
            if (Boolean.FALSE.equals(merchant.getIsActive())) {
                merchantSessions.remove(token);
                return Optional.empty();
            }
            session.setMerchantName(merchant.getName());
            session.setCurrency(merchant.getCurrency());
            session.setSubscriptionTier(merchant.getSubscriptionTier());
            session.setSubscriptionStatus("ACTIVE");
            return Optional.of(session);
        } catch (ResourceNotFoundException ex) {
            merchantSessions.remove(token);
            return Optional.empty();
        }
    }

    public Optional<AdminLoginResponse> resolveActiveAdminSession(HttpServletRequest request) {
        String masterKeyHeader = request.getHeader(ADMIN_MASTER_KEY_HEADER);
        if (isValidAdminMasterKey(masterKeyHeader)) {
            return Optional.of(AdminLoginResponse.builder()
                    .sessionToken("master-key-direct")
                    .role("SUPER_ADMIN")
                    .expiresAt(OffsetDateTime.now().plusHours(1))
                    .build());
        }

        String token = extractToken(request, ADMIN_SESSION_HEADER, ADMIN_SESSION_COOKIE);
        if (token == null || token.isBlank()) {
            return Optional.empty();
        }

        AdminLoginResponse session = adminSessions.get(token);
        if (session == null) {
            return Optional.empty();
        }
        if (session.getExpiresAt().isBefore(OffsetDateTime.now())) {
            adminSessions.remove(token);
            return Optional.empty();
        }
        return Optional.of(session);
    }

    public void logoutMerchant(HttpServletRequest request) {
        String token = extractToken(request, MERCHANT_SESSION_HEADER, MERCHANT_SESSION_COOKIE);
        if (token != null) {
            merchantSessions.remove(token);
        }
    }

    public void logoutAdmin(HttpServletRequest request) {
        String token = extractToken(request, ADMIN_SESSION_HEADER, ADMIN_SESSION_COOKIE);
        if (token != null) {
            adminSessions.remove(token);
        }
    }

    public boolean isValidAdminMasterKey(String providedKey) {
        if (adminMasterKey.isEmpty() || providedKey == null || providedKey.isBlank()) {
            return false;
        }
        return constantTimeEquals(adminMasterKey, providedKey.trim());
    }

    private String extractToken(HttpServletRequest request, String headerName, String cookieName) {
        String headerVal = request.getHeader(headerName);
        if (headerVal != null && !headerVal.isBlank()) {
            return headerVal.trim();
        }
        Cookie[] cookies = request.getCookies();
        if (cookies != null) {
            for (Cookie cookie : cookies) {
                if (cookieName.equals(cookie.getName()) && cookie.getValue() != null && !cookie.getValue().isBlank()) {
                    return cookie.getValue().trim();
                }
            }
        }
        return null;
    }

    private boolean constantTimeEquals(String expected, String actual) {
        return MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                actual.getBytes(StandardCharsets.UTF_8)
        );
    }

    private String generateSecureToken() {
        byte[] bytes = new byte[32];
        secureRandom.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}


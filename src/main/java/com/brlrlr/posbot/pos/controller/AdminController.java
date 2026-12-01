package com.brlrlr.posbot.pos.controller;

import com.brlrlr.posbot.common.ApiResponse;
import com.brlrlr.posbot.common.exception.UnauthorizedException;
import com.brlrlr.posbot.pos.dto.CreateMerchantRequest;
import com.brlrlr.posbot.pos.dto.MerchantResponse;
import com.brlrlr.posbot.pos.dto.UpdateMerchantStatusRequest;
import com.brlrlr.posbot.pos.dto.UpdateMerchantTokenRequest;
import com.brlrlr.posbot.pos.service.MerchantService;
import com.brlrlr.posbot.security.PortalSessionService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

@Slf4j
@RestController
@RequestMapping("/api/v1/admin/merchants")
@RequiredArgsConstructor
public class AdminController {

    private final MerchantService merchantService;
    private final PortalSessionService portalSessionService;

    @GetMapping
    public ResponseEntity<ApiResponse<List<MerchantResponse>>> listMerchants(HttpServletRequest httpRequest) {
        verifyAdminAccess(httpRequest);
        List<MerchantResponse> merchants = merchantService.listMerchants();
        return ResponseEntity.ok(ApiResponse.ok(merchants));
    }

    @PostMapping
    public ResponseEntity<ApiResponse<MerchantResponse>> registerMerchant(
            HttpServletRequest httpRequest,
            @Valid @RequestBody CreateMerchantRequest request
    ) {
        verifyAdminAccess(httpRequest);
        MerchantResponse created = merchantService.createMerchant(request);
        log.info("AdminController registered new merchant: tenantId={}, name='{}', tier={}",
                created.getId(), created.getName(), created.getSubscriptionTier());
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.ok("Merchant registered successfully", created));
    }

    @PatchMapping("/{tenantId}/status")
    public ResponseEntity<ApiResponse<MerchantResponse>> updateMerchantStatus(
            HttpServletRequest httpRequest,
            @PathVariable UUID tenantId,
            @Valid @RequestBody UpdateMerchantStatusRequest request
    ) {
        verifyAdminAccess(httpRequest);
        MerchantResponse updated = merchantService.updateMerchantStatus(tenantId, request);
        log.info("AdminController updated merchant status: tenantId={}, isActive={}, subscriptionStatus={}",
                tenantId, updated.getIsActive(), updated.getSubscriptionStatus());
        return ResponseEntity.ok(ApiResponse.ok("Merchant status updated successfully", updated));
    }

    @PatchMapping("/{tenantId}/token")
    public ResponseEntity<ApiResponse<MerchantResponse>> updateMerchantToken(
            HttpServletRequest httpRequest,
            @PathVariable UUID tenantId,
            @Valid @RequestBody UpdateMerchantTokenRequest request
    ) {
        verifyAdminAccess(httpRequest);
        MerchantResponse updated = merchantService.updateMerchantToken(tenantId, request);
        log.info("AdminController rotated Telegram Bot Token for merchant: tenantId={}, maskedToken={}",
                tenantId, updated.getMaskedBotToken());
        return ResponseEntity.ok(ApiResponse.ok("Merchant Telegram Bot Token updated successfully", updated));
    }

    private void verifyAdminAccess(HttpServletRequest httpRequest) {
        if (portalSessionService.resolveActiveAdminSession(httpRequest).isEmpty()) {
            log.warn("Rejected unauthorized request to {}", httpRequest.getRequestURI());
            throw new UnauthorizedException("Missing or invalid super-admin session or X-Admin-Master-Key header");
        }
    }
}

package com.brlrlr.posbot.security;

import com.brlrlr.posbot.common.ApiResponse;
import com.brlrlr.posbot.common.exception.UnauthorizedException;
import com.brlrlr.posbot.security.dto.AdminLoginRequest;
import com.brlrlr.posbot.security.dto.AdminLoginResponse;
import com.brlrlr.posbot.security.dto.MerchantLoginRequest;
import com.brlrlr.posbot.security.dto.MerchantLoginResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/auth")
@RequiredArgsConstructor
public class AuthController {

    private final PortalSessionService portalSessionService;

    @PostMapping("/merchant/login")
    public ResponseEntity<ApiResponse<MerchantLoginResponse>> merchantLogin(
            @RequestBody MerchantLoginRequest request,
            HttpServletResponse response
    ) {
        MerchantLoginResponse session = portalSessionService.loginMerchant(request);
        ResponseCookie cookie = ResponseCookie.from(PortalSessionService.MERCHANT_SESSION_COOKIE, session.getSessionToken())
                .httpOnly(true)
                .path("/")
                .maxAge(PortalSessionService.SESSION_TTL)
                .sameSite("Lax")
                .build();
        response.addHeader(HttpHeaders.SET_COOKIE, cookie.toString());
        return ResponseEntity.ok(ApiResponse.ok("Merchant authenticated successfully", session));
    }

    @GetMapping("/merchant/me")
    public ResponseEntity<ApiResponse<MerchantLoginResponse>> currentMerchant(HttpServletRequest request) {
        MerchantLoginResponse session = portalSessionService.resolveActiveMerchantSession(request)
                .orElseThrow(() -> new UnauthorizedException("No active merchant session"));
        return ResponseEntity.ok(ApiResponse.ok(session));
    }

    @PostMapping("/merchant/logout")
    public ResponseEntity<ApiResponse<Void>> merchantLogout(
            HttpServletRequest request,
            HttpServletResponse response
    ) {
        portalSessionService.logoutMerchant(request);
        ResponseCookie clearCookie = ResponseCookie.from(PortalSessionService.MERCHANT_SESSION_COOKIE, "")
                .httpOnly(true)
                .path("/")
                .maxAge(0)
                .sameSite("Lax")
                .build();
        response.addHeader(HttpHeaders.SET_COOKIE, clearCookie.toString());
        return ResponseEntity.ok(ApiResponse.ok("Merchant logged out", null));
    }

    @PostMapping("/admin/login")
    public ResponseEntity<ApiResponse<AdminLoginResponse>> adminLogin(
            @Valid @RequestBody AdminLoginRequest request,
            HttpServletResponse response
    ) {
        AdminLoginResponse session = portalSessionService.loginAdmin(request.getAdminKey());
        ResponseCookie cookie = ResponseCookie.from(PortalSessionService.ADMIN_SESSION_COOKIE, session.getSessionToken())
                .httpOnly(true)
                .path("/")
                .maxAge(PortalSessionService.SESSION_TTL)
                .sameSite("Lax")
                .build();
        response.addHeader(HttpHeaders.SET_COOKIE, cookie.toString());
        return ResponseEntity.ok(ApiResponse.ok("Super-Admin authenticated successfully", session));
    }

    @GetMapping("/admin/me")
    public ResponseEntity<ApiResponse<AdminLoginResponse>> currentAdmin(HttpServletRequest request) {
        AdminLoginResponse session = portalSessionService.resolveActiveAdminSession(request)
                .orElseThrow(() -> new UnauthorizedException("No active super-admin session"));
        return ResponseEntity.ok(ApiResponse.ok(session));
    }

    @PostMapping("/admin/logout")
    public ResponseEntity<ApiResponse<Void>> adminLogout(
            HttpServletRequest request,
            HttpServletResponse response
    ) {
        portalSessionService.logoutAdmin(request);
        ResponseCookie clearCookie = ResponseCookie.from(PortalSessionService.ADMIN_SESSION_COOKIE, "")
                .httpOnly(true)
                .path("/")
                .maxAge(0)
                .sameSite("Lax")
                .build();
        response.addHeader(HttpHeaders.SET_COOKIE, clearCookie.toString());
        return ResponseEntity.ok(ApiResponse.ok("Super-Admin logged out", null));
    }
}


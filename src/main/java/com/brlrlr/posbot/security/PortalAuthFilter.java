package com.brlrlr.posbot.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

@Component
@RequiredArgsConstructor
public class PortalAuthFilter extends OncePerRequestFilter {

    private final PortalSessionService portalSessionService;

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain
    ) throws ServletException, IOException {
        String uri = request.getRequestURI();

        if ("/pos.html".equals(uri)) {
            if (portalSessionService.resolveActiveMerchantSession(request).isEmpty()) {
                response.sendRedirect("/merchant-login.html");
                return;
            }
        } else if ("/admin.html".equals(uri)) {
            if (portalSessionService.resolveActiveAdminSession(request).isEmpty()) {
                response.sendRedirect("/admin-login.html");
                return;
            }
        }

        filterChain.doFilter(request, response);
    }
}


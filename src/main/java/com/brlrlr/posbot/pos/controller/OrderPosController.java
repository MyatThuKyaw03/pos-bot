package com.brlrlr.posbot.pos.controller;

import com.brlrlr.posbot.common.ApiResponse;
import com.brlrlr.posbot.order.dto.CreateReservationOrderRequest;
import com.brlrlr.posbot.order.dto.OrderResponse;
import com.brlrlr.posbot.order.entity.OrderStatus;
import com.brlrlr.posbot.order.service.OrderReservationService;
import com.brlrlr.posbot.order.service.OrderSlipImageService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/pos/orders")
@RequiredArgsConstructor
public class OrderPosController {

    private final OrderReservationService orderReservationService;
    private final OrderSlipImageService orderSlipImageService;

    /**
     * Streams the Order Slip PNG for the given order, generating it on the fly if it does not exist yet.
     */
    @GetMapping("/{orderId}/slip-image")
    public ResponseEntity<byte[]> getOrderSlipImage(
            @PathVariable UUID orderId,
            @RequestHeader(value = "X-Tenant-Id", required = false) UUID tenantHeader,
            @RequestParam(value = "tenantId", required = false) UUID tenantParam
    ) {
        UUID tenantId = resolveTenantId(tenantHeader, tenantParam, null);
        byte[] png = orderSlipImageService.getSlipPngBytes(tenantId, orderId);
        return ResponseEntity.ok()
                .contentType(MediaType.IMAGE_PNG)
                .cacheControl(CacheControl.noStore())
                .header("Content-Disposition", "inline; filename=\"order-slip-" + orderId + ".png\"")
                .body(png);
    }

    @PostMapping
    public ResponseEntity<ApiResponse<OrderResponse>> createReservationOrder(
            @RequestHeader(value = "X-Tenant-Id", required = false) UUID tenantHeader,
            @RequestParam(value = "tenantId", required = false) UUID tenantParam,
            @Valid @RequestBody CreateReservationOrderRequest request
    ) {
        UUID tenantId = resolveTenantId(tenantHeader, tenantParam, request.getTenantId());
        OrderResponse created = orderReservationService.createReservationOrder(
                tenantId,
                request.getCustomerChatId(),
                request.getCustomerName(),
                request.getCustomerPhone(),
                request.getCustomerAddress(),
                request.getItems()
        );
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.ok("Order reservation created successfully", created));
    }

    @GetMapping
    public ResponseEntity<ApiResponse<List<OrderResponse>>> listOrders(
            @RequestHeader(value = "X-Tenant-Id", required = false) UUID tenantHeader,
            @RequestParam(value = "tenantId", required = false) UUID tenantParam,
            @RequestParam(value = "status", required = false) OrderStatus status
    ) {
        UUID tenantId = resolveTenantId(tenantHeader, tenantParam, null);
        return ResponseEntity.ok(ApiResponse.ok(orderReservationService.listOrders(tenantId, status)));
    }

    @GetMapping("/{orderId}")
    public ResponseEntity<ApiResponse<OrderResponse>> getOrder(
            @PathVariable UUID orderId,
            @RequestHeader(value = "X-Tenant-Id", required = false) UUID tenantHeader,
            @RequestParam(value = "tenantId", required = false) UUID tenantParam
    ) {
        UUID tenantId = resolveTenantId(tenantHeader, tenantParam, null);
        return ResponseEntity.ok(ApiResponse.ok(orderReservationService.getOrder(tenantId, orderId)));
    }

    @PostMapping("/{orderId}/confirm")
    public ResponseEntity<ApiResponse<OrderResponse>> confirmOrder(
            @PathVariable UUID orderId,
            @RequestHeader(value = "X-Tenant-Id", required = false) UUID tenantHeader,
            @RequestParam(value = "tenantId", required = false) UUID tenantParam
    ) {
        UUID tenantId = resolveTenantId(tenantHeader, tenantParam, null);
        OrderResponse confirmed = orderReservationService.confirmOrderFromPos(tenantId, orderId);
        return ResponseEntity.ok(ApiResponse.ok("Order confirmed successfully", confirmed));
    }

    @PostMapping("/{orderId}/cancel")
    public ResponseEntity<ApiResponse<OrderResponse>> cancelOrder(
            @PathVariable UUID orderId,
            @RequestHeader(value = "X-Tenant-Id", required = false) UUID tenantHeader,
            @RequestParam(value = "tenantId", required = false) UUID tenantParam
    ) {
        UUID tenantId = resolveTenantId(tenantHeader, tenantParam, null);
        OrderResponse cancelled = orderReservationService.cancelOrderFromPos(tenantId, orderId);
        return ResponseEntity.ok(ApiResponse.ok("Order cancelled and reserved stock released", cancelled));
    }

    private UUID resolveTenantId(UUID headerTenantId, UUID paramTenantId, UUID bodyTenantId) {
        if (headerTenantId != null) {
            return headerTenantId;
        }
        if (paramTenantId != null) {
            return paramTenantId;
        }
        if (bodyTenantId != null) {
            return bodyTenantId;
        }
        throw new IllegalArgumentException("Tenant ID is required via 'X-Tenant-Id' header, 'tenantId' query param, or request body");
    }
}


package com.brlrlr.posbot.pos.controller;

import com.brlrlr.posbot.common.ApiResponse;
import com.brlrlr.posbot.pos.dto.CreateProductRequest;
import com.brlrlr.posbot.pos.dto.ProductResponse;
import com.brlrlr.posbot.pos.dto.UpdateProductRequest;
import com.brlrlr.posbot.pos.service.ProductService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/pos/products")
@RequiredArgsConstructor
public class ProductPosController {

    private final ProductService productService;

    @PostMapping
    public ResponseEntity<ApiResponse<ProductResponse>> createProduct(
            @RequestHeader(value = "X-Tenant-Id", required = false) UUID tenantHeader,
            @RequestParam(value = "tenantId", required = false) UUID tenantParam,
            @Valid @RequestBody CreateProductRequest request
    ) {
        UUID tenantId = resolveTenantId(tenantHeader, tenantParam, request.getTenantId());
        ProductResponse created = productService.createProduct(tenantId, request);
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.ok("Product created successfully", created));
    }

    @PatchMapping("/{productId}")
    public ResponseEntity<ApiResponse<ProductResponse>> patchProduct(
            @PathVariable UUID productId,
            @RequestHeader(value = "X-Tenant-Id", required = false) UUID tenantHeader,
            @RequestParam(value = "tenantId", required = false) UUID tenantParam,
            @Valid @RequestBody UpdateProductRequest request
    ) {
        UUID tenantId = resolveTenantId(tenantHeader, tenantParam, request.getTenantId());
        ProductResponse updated = productService.updateProduct(tenantId, productId, request);
        return ResponseEntity.ok(ApiResponse.ok("Product updated successfully", updated));
    }

    @PutMapping("/{productId}")
    public ResponseEntity<ApiResponse<ProductResponse>> putProduct(
            @PathVariable UUID productId,
            @RequestHeader(value = "X-Tenant-Id", required = false) UUID tenantHeader,
            @RequestParam(value = "tenantId", required = false) UUID tenantParam,
            @Valid @RequestBody UpdateProductRequest request
    ) {
        UUID tenantId = resolveTenantId(tenantHeader, tenantParam, request.getTenantId());
        ProductResponse updated = productService.updateProduct(tenantId, productId, request);
        return ResponseEntity.ok(ApiResponse.ok("Product updated successfully", updated));
    }

    @GetMapping
    public ResponseEntity<ApiResponse<List<ProductResponse>>> listProducts(
            @RequestHeader(value = "X-Tenant-Id", required = false) UUID tenantHeader,
            @RequestParam(value = "tenantId", required = false) UUID tenantParam
    ) {
        UUID tenantId = resolveTenantId(tenantHeader, tenantParam, null);
        return ResponseEntity.ok(ApiResponse.ok(productService.listProducts(tenantId)));
    }

    @GetMapping("/{productId}")
    public ResponseEntity<ApiResponse<ProductResponse>> getProduct(
            @PathVariable UUID productId,
            @RequestHeader(value = "X-Tenant-Id", required = false) UUID tenantHeader,
            @RequestParam(value = "tenantId", required = false) UUID tenantParam
    ) {
        UUID tenantId = resolveTenantId(tenantHeader, tenantParam, null);
        return ResponseEntity.ok(ApiResponse.ok(productService.getProduct(tenantId, productId)));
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


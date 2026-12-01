package com.brlrlr.posbot.pos.controller;

import com.brlrlr.posbot.common.ApiResponse;
import com.brlrlr.posbot.pos.dto.CreateMerchantRequest;
import com.brlrlr.posbot.pos.dto.MerchantResponse;
import com.brlrlr.posbot.pos.dto.UpdateMerchantRequest;
import com.brlrlr.posbot.pos.service.MerchantService;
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
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/pos/merchants")
@RequiredArgsConstructor
public class MerchantPosController {

    private final MerchantService merchantService;

    @PostMapping
    public ResponseEntity<ApiResponse<MerchantResponse>> createMerchant(
            @Valid @RequestBody CreateMerchantRequest request
    ) {
        MerchantResponse created = merchantService.createMerchant(request);
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.ok("Merchant created successfully", created));
    }

    @GetMapping
    public ResponseEntity<ApiResponse<List<MerchantResponse>>> listMerchants() {
        return ResponseEntity.ok(ApiResponse.ok(merchantService.listMerchants()));
    }

    @GetMapping("/{merchantId}")
    public ResponseEntity<ApiResponse<MerchantResponse>> getMerchant(@PathVariable UUID merchantId) {
        return ResponseEntity.ok(ApiResponse.ok(merchantService.getMerchant(merchantId)));
    }

    @PatchMapping("/{merchantId}")
    public ResponseEntity<ApiResponse<MerchantResponse>> patchMerchant(
            @PathVariable UUID merchantId,
            @Valid @RequestBody UpdateMerchantRequest request
    ) {
        MerchantResponse updated = merchantService.updateMerchant(merchantId, request);
        return ResponseEntity.ok(ApiResponse.ok("Merchant updated successfully", updated));
    }

    @PutMapping("/{merchantId}")
    public ResponseEntity<ApiResponse<MerchantResponse>> putMerchant(
            @PathVariable UUID merchantId,
            @Valid @RequestBody UpdateMerchantRequest request
    ) {
        MerchantResponse updated = merchantService.updateMerchant(merchantId, request);
        return ResponseEntity.ok(ApiResponse.ok("Merchant updated successfully", updated));
    }
}

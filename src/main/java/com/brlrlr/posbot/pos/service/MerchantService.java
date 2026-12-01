package com.brlrlr.posbot.pos.service;

import com.brlrlr.posbot.common.exception.ResourceNotFoundException;
import com.brlrlr.posbot.pos.dto.CreateMerchantRequest;
import com.brlrlr.posbot.pos.dto.MerchantResponse;
import com.brlrlr.posbot.pos.dto.UpdateMerchantRequest;
import com.brlrlr.posbot.pos.dto.UpdateMerchantStatusRequest;
import com.brlrlr.posbot.pos.dto.UpdateMerchantTokenRequest;
import com.brlrlr.posbot.pos.entity.Merchant;
import com.brlrlr.posbot.pos.repository.MerchantRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class MerchantService {

    private final MerchantRepository merchantRepository;

    @Transactional
    public MerchantResponse createMerchant(CreateMerchantRequest request) {
        String currency = (request.getCurrency() == null || request.getCurrency().isBlank())
                ? "MMK"
                : request.getCurrency().trim().toUpperCase();

        String tier = (request.getSubscriptionTier() == null || request.getSubscriptionTier().isBlank())
                ? "GROWTH"
                : request.getSubscriptionTier().trim().toUpperCase();

        Boolean isActive = request.getIsActive() != null ? request.getIsActive() : Boolean.TRUE;

        Merchant merchant = Merchant.builder()
                .name(request.getName().trim())
                .telegramBotToken(request.getTelegramBotToken() != null ? request.getTelegramBotToken().trim() : null)
                .currency(currency)
                .subscriptionTier(tier)
                .isActive(isActive)
                .build();

        Merchant saved = merchantRepository.save(merchant);
        return MerchantResponse.fromEntity(saved);
    }

    @Transactional
    public MerchantResponse updateMerchant(UUID merchantId, UpdateMerchantRequest request) {
        Merchant merchant = getMerchantEntity(merchantId);

        if (request.getName() != null && !request.getName().isBlank()) {
            merchant.setName(request.getName().trim());
        }
        if (request.getCurrency() != null && !request.getCurrency().isBlank()) {
            merchant.setCurrency(request.getCurrency().trim().toUpperCase());
        }
        if (request.getTelegramBotToken() != null) {
            merchant.setTelegramBotToken(request.getTelegramBotToken().trim());
        }
        if (request.getSubscriptionTier() != null && !request.getSubscriptionTier().isBlank()) {
            merchant.setSubscriptionTier(request.getSubscriptionTier().trim().toUpperCase());
        }
        if (request.getIsActive() != null) {
            merchant.setIsActive(request.getIsActive());
        }

        Merchant saved = merchantRepository.saveAndFlush(merchant);
        return MerchantResponse.fromEntity(saved);
    }

    @Transactional
    public MerchantResponse updateMerchantStatus(UUID tenantId, UpdateMerchantStatusRequest request) {
        if (request == null || (request.getIsActive() == null
                && (request.getSubscriptionStatus() == null || request.getSubscriptionStatus().isBlank()))) {
            throw new IllegalArgumentException("Either isActive or subscriptionStatus must be provided");
        }

        Merchant merchant = getMerchantEntity(tenantId);
        if (request.getIsActive() != null) {
            merchant.setIsActive(request.getIsActive());
        } else {
            String status = request.getSubscriptionStatus().trim().toUpperCase();
            if ("ACTIVE".equals(status)) {
                merchant.setIsActive(Boolean.TRUE);
            } else if ("SUSPENDED".equals(status)) {
                merchant.setIsActive(Boolean.FALSE);
            } else {
                throw new IllegalArgumentException("subscriptionStatus must be ACTIVE or SUSPENDED");
            }
        }

        Merchant saved = merchantRepository.saveAndFlush(merchant);
        return MerchantResponse.fromEntity(saved);
    }

    @Transactional
    public MerchantResponse updateMerchantToken(UUID tenantId, UpdateMerchantTokenRequest request) {
        if (request == null || request.getTelegramBotToken() == null || request.getTelegramBotToken().isBlank()) {
            throw new IllegalArgumentException("Telegram bot token is required");
        }

        Merchant merchant = getMerchantEntity(tenantId);
        merchant.setTelegramBotToken(request.getTelegramBotToken().trim());

        Merchant saved = merchantRepository.saveAndFlush(merchant);
        return MerchantResponse.fromEntity(saved);
    }

    @Transactional(readOnly = true)
    public Merchant getMerchantEntity(UUID merchantId) {
        return merchantRepository.findById(merchantId)
                .orElseThrow(() -> new ResourceNotFoundException("Merchant not found with id: " + merchantId));
    }

    @Transactional(readOnly = true)
    public MerchantResponse getMerchant(UUID merchantId) {
        return MerchantResponse.fromEntity(getMerchantEntity(merchantId));
    }

    @Transactional(readOnly = true)
    public List<MerchantResponse> listMerchants() {
        return merchantRepository.findAll(Sort.by(Sort.Direction.ASC, "createdAt")).stream()
                .map(MerchantResponse::fromEntity)
                .toList();
    }
}

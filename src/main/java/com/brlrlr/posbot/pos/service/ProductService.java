package com.brlrlr.posbot.pos.service;

import com.brlrlr.posbot.common.exception.ConflictException;
import com.brlrlr.posbot.common.exception.ResourceNotFoundException;
import com.brlrlr.posbot.pos.dto.CreateProductRequest;
import com.brlrlr.posbot.pos.dto.ProductResponse;
import com.brlrlr.posbot.pos.dto.UpdateProductRequest;
import com.brlrlr.posbot.pos.entity.Merchant;
import com.brlrlr.posbot.pos.entity.Product;
import com.brlrlr.posbot.pos.model.ProductVariant;
import com.brlrlr.posbot.pos.repository.ProductRepository;
import jakarta.persistence.OptimisticLockException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class ProductService {

    private final ProductRepository productRepository;
    private final MerchantService merchantService;

    @Transactional
    public ProductResponse createProduct(UUID tenantId, CreateProductRequest request) {
        Merchant merchant = merchantService.getMerchantEntity(tenantId);
        String normalizedSku = request.getSku().trim();

        if (productRepository.existsByTenantIdAndSku(tenantId, normalizedSku)) {
            throw new ConflictException(
                    String.format("Product with SKU '%s' already exists for tenant %s", normalizedSku, tenantId)
            );
        }

        String normalizedCategory = (request.getCategory() != null && !request.getCategory().isBlank())
                ? request.getCategory().trim()
                : null;

        List<ProductVariant> variants = sanitizeVariants(request.getVariants());
        int initialStock = request.getInitialStock() != null ? request.getInitialStock() : 0;
        if (!variants.isEmpty()) {
            initialStock = variants.stream()
                    .mapToInt(v -> v.getTotalStock() != null ? v.getTotalStock() : 0)
                    .sum();
        }

        Product product = Product.builder()
                .tenantId(tenantId)
                .sku(normalizedSku)
                .name(request.getName().trim())
                .category(normalizedCategory)
                .variantAttributes(sanitizeVariantAttributes(request.getVariantAttributes()))
                .variants(variants)
                .price(request.getPrice())
                .totalStock(initialStock)
                .reservedStock(0)
                .isActive(request.getIsActive() != null ? request.getIsActive() : true)
                .build();

        Product saved = productRepository.saveAndFlush(product);
        return ProductResponse.fromEntity(saved, merchant.getCurrency());
    }

    @Transactional
    public ProductResponse updateProduct(UUID tenantId, UUID productId, UpdateProductRequest request) {
        Merchant merchant = merchantService.getMerchantEntity(tenantId);

        Product product = productRepository.findByIdAndTenantId(productId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException(
                        String.format("Product %s not found for tenant %s", productId, tenantId)
                ));

        if (request.getVersion() != null && !Objects.equals(request.getVersion(), product.getVersion())) {
            throw new OptimisticLockException(
                    String.format("Version mismatch for product %s: expected=%d, current=%d",
                            productId, request.getVersion(), product.getVersion())
            );
        }

        if (request.getStockDelta() != null && request.getTotalStock() != null) {
            throw new IllegalArgumentException("Specify either stockDelta or totalStock, not both");
        }

        if (request.getName() != null && !request.getName().isBlank()) {
            product.setName(request.getName().trim());
        }

        if (request.getCategory() != null) {
            product.setCategory(request.getCategory().isBlank() ? null : request.getCategory().trim());
        }

        if (request.getVariantAttributes() != null) {
            product.setVariantAttributes(sanitizeVariantAttributes(request.getVariantAttributes()));
        }

        if (request.getVariants() != null) {
            product.setVariants(sanitizeVariants(request.getVariants()));
            product.recalculateParentStockFromVariants();
        }

        if (request.getPrice() != null) {
            product.setPrice(request.getPrice());
        }

        if (request.getStockDelta() != null) {
            product.adjustStock(request.getStockDelta());
        } else if (request.getTotalStock() != null) {
            product.updateTotalStock(request.getTotalStock());
        }

        if (request.getIsActive() != null) {
            product.setIsActive(request.getIsActive());
        }

        Product saved = productRepository.saveAndFlush(product);
        return ProductResponse.fromEntity(saved, merchant.getCurrency());
    }

    @Transactional(readOnly = true)
    public List<ProductResponse> listProducts(UUID tenantId) {
        Merchant merchant = merchantService.getMerchantEntity(tenantId);
        return productRepository.findAllByTenantIdOrderBySkuAsc(tenantId).stream()
                .map(product -> ProductResponse.fromEntity(product, merchant.getCurrency()))
                .toList();
    }

    @Transactional(readOnly = true)
    public ProductResponse getProduct(UUID tenantId, UUID productId) {
        Merchant merchant = merchantService.getMerchantEntity(tenantId);
        Product product = productRepository.findByIdAndTenantId(productId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException(
                        String.format("Product %s not found for tenant %s", productId, tenantId)
                ));
        return ProductResponse.fromEntity(product, merchant.getCurrency());
    }

    private Map<String, String> sanitizeVariantAttributes(Map<String, String> raw) {
        Map<String, String> clean = new LinkedHashMap<>();
        if (raw == null || raw.isEmpty()) {
            return clean;
        }
        for (Map.Entry<String, String> entry : raw.entrySet()) {
            if (entry.getKey() != null && !entry.getKey().isBlank()
                    && entry.getValue() != null && !entry.getValue().isBlank()) {
                clean.put(entry.getKey().trim(), entry.getValue().trim());
            }
        }
        return clean;
    }

    private List<ProductVariant> sanitizeVariants(List<ProductVariant> raw) {
        if (raw == null || raw.isEmpty()) {
            return new ArrayList<>();
        }
        List<ProductVariant> clean = new ArrayList<>();
        for (ProductVariant v : raw) {
            if (v == null || v.getVariantSku() == null || v.getVariantSku().isBlank()) {
                continue;
            }
            clean.add(ProductVariant.builder()
                    .variantSku(v.getVariantSku().trim())
                    .attributes(v.getAttributes() != null ? sanitizeVariantAttributes(v.getAttributes()) : new LinkedHashMap<>())
                    .totalStock(v.getTotalStock() != null ? Math.max(0, v.getTotalStock()) : 0)
                    .reservedStock(v.getReservedStock() != null ? Math.max(0, v.getReservedStock()) : 0)
                    .build());
        }
        return clean;
    }
}


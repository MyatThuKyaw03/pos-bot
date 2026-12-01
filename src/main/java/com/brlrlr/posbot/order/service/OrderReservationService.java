package com.brlrlr.posbot.order.service;

import com.brlrlr.posbot.bot.service.TelegramBotClient;
import com.brlrlr.posbot.common.exception.ConflictException;
import com.brlrlr.posbot.common.exception.ResourceNotFoundException;
import com.brlrlr.posbot.order.dto.OrderItemRequest;
import com.brlrlr.posbot.order.dto.OrderResponse;
import com.brlrlr.posbot.order.entity.Order;
import com.brlrlr.posbot.order.entity.OrderItem;
import com.brlrlr.posbot.order.entity.OrderStatus;
import com.brlrlr.posbot.order.repository.OrderRepository;
import com.brlrlr.posbot.pos.entity.Merchant;
import com.brlrlr.posbot.pos.entity.Product;
import com.brlrlr.posbot.pos.model.ProductVariant;
import com.brlrlr.posbot.pos.repository.ProductRepository;
import com.brlrlr.posbot.pos.service.MerchantService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

@Service
@RequiredArgsConstructor
public class OrderReservationService {

        public static final int RESERVATION_TTL_MINUTES = 15;
        private static final DateTimeFormatter ORDER_DATE_FMT = DateTimeFormatter.ofPattern("yyyyMMdd");

        private final OrderRepository orderRepository;
        private final ProductRepository productRepository;
        private final MerchantService merchantService;
        private final TelegramBotClient telegramBotClient;
        private final OrderSlipImageService orderSlipImageService;

        @Transactional
        public OrderResponse createReservationOrder(
                        UUID tenantId,
                        String customerChatId,
                        String customerName,
                        List<OrderItemRequest> items) {
                return createReservationOrder(tenantId, customerChatId, customerName, null, null, items);
        }

        @Transactional
        public OrderResponse createReservationOrder(
                        UUID tenantId,
                        String customerChatId,
                        String customerName,
                        String customerPhone,
                        String customerAddress,
                        List<OrderItemRequest> items) {
                if (items == null || items.isEmpty()) {
                        throw new IllegalArgumentException("Reservation order must contain at least one item");
                }

                Merchant merchant = merchantService.getMerchantEntity(tenantId);

                // 1. Resolve products for all items and validate quantities
                List<UUID> resolvedProductIds = new ArrayList<>();
                for (OrderItemRequest itemReq : items) {
                        if (itemReq.getQuantity() == null || itemReq.getQuantity() <= 0) {
                                throw new IllegalArgumentException("Item quantity must be at least 1");
                        }
                        Product resolved = resolveProduct(tenantId, itemReq);
                        resolvedProductIds.add(resolved.getId());
                }

                // 2. Lock products in sorted order to avoid deadlock across concurrent transactions
                List<UUID> sortedUniqueProductIds = resolvedProductIds.stream().distinct().sorted().toList();
                Map<UUID, Product> lockedProducts = new LinkedHashMap<>();
                for (UUID pid : sortedUniqueProductIds) {
                        Product locked = productRepository.findByIdAndTenantIdForUpdate(pid, tenantId)
                                        .orElseThrow(() -> new ResourceNotFoundException(
                                                        String.format("Product %s not found for tenant %s", pid, tenantId)));
                        if (!Boolean.TRUE.equals(locked.getIsActive())) {
                                throw new IllegalArgumentException(
                                                "Product SKU '" + locked.getSku() + "' is not active");
                        }
                        lockedProducts.put(pid, locked);
                }

                OffsetDateTime now = OffsetDateTime.now();
                Order order = Order.builder()
                                .tenantId(tenantId)
                                .orderNumber(generateOrderNumber(now))
                                .customerChatId(customerChatId)
                                .customerName(customerName)
                                .customerPhone(customerPhone)
                                .customerAddress(customerAddress)
                                .status(OrderStatus.PENDING)
                                .expiresAt(now.plusMinutes(RESERVATION_TTL_MINUTES))
                                .totalAmount(BigDecimal.ZERO)
                                .createdAt(now)
                                .items(new ArrayList<>())
                                .build();

                BigDecimal totalAmount = BigDecimal.ZERO;

                // 3. Process each item line individually (CRITICAL: distinct variants are NEVER merged into one line!)
                for (int i = 0; i < items.size(); i++) {
                        OrderItemRequest itemReq = items.get(i);
                        UUID pid = resolvedProductIds.get(i);
                        Product product = lockedProducts.get(pid);
                        int qty = itemReq.getQuantity();

                        String effectiveVariantSku = resolveEffectiveVariantSku(product, itemReq);
                        Map<String, String> effectiveAttributes = resolveEffectiveVariantAttributes(
                                        product, effectiveVariantSku, itemReq);

                        // Atomically checks available_stock >= qty and increments reserved_stock
                        // On products with variants, this operates at leaf variant level & updates parent stock
                        if (product.hasVariants()) {
                                product.reserveVariantStock(effectiveVariantSku, qty);
                        } else {
                                product.reserveStock(qty);
                        }

                        BigDecimal unitPrice = product.getPrice();
                        BigDecimal subtotal = unitPrice.multiply(BigDecimal.valueOf(qty));
                        totalAmount = totalAmount.add(subtotal);

                        OrderItem orderItem = OrderItem.builder()
                                        .tenantId(tenantId)
                                        .order(order)
                                        .productId(product.getId())
                                        .sku(product.getSku())
                                        .variantSku(effectiveVariantSku)
                                        .variantAttributes(effectiveAttributes)
                                        .quantity(qty)
                                        .unitPrice(unitPrice)
                                        .subtotal(subtotal)
                                        .build();

                        order.getItems().add(orderItem);
                }

                // 4. Save updated product stock states
                for (Product p : lockedProducts.values()) {
                        productRepository.save(p);
                }

                order.setTotalAmount(totalAmount);
                Order savedOrder = orderRepository.saveAndFlush(order);
                return OrderResponse.fromEntity(savedOrder, merchant.getCurrency());
        }

        @Transactional
        public OrderResponse confirmOrderFromPos(UUID tenantId, UUID orderId) {
                Merchant merchant = merchantService.getMerchantEntity(tenantId);

                Order order = orderRepository.findByIdAndTenantIdForUpdate(orderId, tenantId)
                                .orElseThrow(() -> new ResourceNotFoundException(
                                                String.format("Order %s not found for tenant %s", orderId, tenantId)));

                if (order.getStatus() != OrderStatus.PENDING) {
                        throw new ConflictException(
                                        String.format("Order %s cannot be confirmed because its status is %s (expected PENDING)",
                                                        orderId, order.getStatus()));
                }

                List<OrderItem> sortedItems = order.getItems().stream()
                                .sorted(Comparator.comparing(OrderItem::getProductId))
                                .toList();

                for (OrderItem item : sortedItems) {
                        Product product = productRepository.findByIdAndTenantIdForUpdate(item.getProductId(), tenantId)
                                        .orElseThrow(() -> new ResourceNotFoundException(
                                                        String.format("Product %s not found for tenant %s",
                                                                        item.getProductId(), tenantId)));

                        if (product.hasVariants() && item.getVariantSku() != null && !item.getVariantSku().isBlank()) {
                                product.confirmVariantStock(item.getVariantSku(), item.getQuantity());
                        } else {
                                product.confirmReservedStock(item.getQuantity());
                        }
                        productRepository.save(product);
                }

                order.setStatus(OrderStatus.CONFIRMED);
                order.setExpiresAt(null);

                Order savedOrder = orderRepository.saveAndFlush(order);
                OrderResponse response = OrderResponse.fromEntity(savedOrder, merchant.getCurrency());

                // Always refresh the Order Slip PNG (CONFIRMED badge), independent of Telegram
                // delivery
                Optional<Path> confirmedSlip = orderSlipImageService.tryGenerateAndStoreSlip(
                                savedOrder.getTenantId(), savedOrder.getId());
                notifyBuyerOrderConfirmed(merchant, savedOrder, confirmedSlip);

                return response;
        }

        private void notifyBuyerOrderConfirmed(Merchant merchant, Order confirmedOrder, Optional<Path> confirmedSlip) {
                if (merchant.getTelegramBotToken() == null || merchant.getTelegramBotToken().isBlank()
                                || confirmedOrder.getCustomerChatId() == null
                                || confirmedOrder.getCustomerChatId().isBlank()) {
                        return;
                }
                // Preferred: send the freshly rendered CONFIRMED Order Slip PNG straight to the
                // customer's chat
                if (sendConfirmedSlipPhoto(merchant, confirmedOrder, confirmedSlip)) {
                        return;
                }
                // Fallback: plain-text confirmation if the slip could not be rendered or sent
                StringBuilder itemsSummary = new StringBuilder();
                for (OrderItem item : confirmedOrder.getItems()) {
                        String itemLabel = item.getVariantSku() != null && !item.getVariantSku().isBlank()
                                        ? String.format("%s (%s)", item.getSku(), item.getVariantSku())
                                        : item.getSku();
                        itemsSummary.append(String.format("\n- *%s* x %d (%s %s)",
                                        itemLabel,
                                        item.getQuantity(),
                                        item.getSubtotal().toPlainString(),
                                        merchant.getCurrency()));
                }
                String confirmationMessage = String.format(
                                "✅ *Order Confirmed!*\nMerchant: *%s*\nOrder Number: `%s`\nStatus: *%s*%s\nTotal: *%s %s*\n\nThank you for your purchase! / ဝယ်ယူအားပေးမှုအတွက် ကျေးဇူးတင်ပါတယ်ရှင့်။",
                                merchant.getName(),
                                confirmedOrder.getOrderNumber(),
                                confirmedOrder.getStatus(),
                                itemsSummary,
                                confirmedOrder.getTotalAmount().toPlainString(),
                                merchant.getCurrency());
                telegramBotClient.sendMessageIfEnabled(
                                merchant.getTelegramBotToken(),
                                confirmedOrder.getCustomerChatId(),
                                confirmationMessage);
        }

        private boolean sendConfirmedSlipPhoto(Merchant merchant, Order confirmedOrder, Optional<Path> slip) {
                if (slip == null || slip.isEmpty()) {
                        return false;
                }
                String caption = String.format(
                                "✅ Order Confirmed! / အော်ဒါအတည်ပြုပြီးပါပြီ\n%s\nOrder: %s\nTotal: %s %s",
                                merchant.getName(),
                                confirmedOrder.getOrderNumber(),
                                confirmedOrder.getTotalAmount().toPlainString(),
                                merchant.getCurrency());
                return telegramBotClient.sendPhotoIfEnabled(
                                merchant.getTelegramBotToken(),
                                confirmedOrder.getCustomerChatId(),
                                slip.get(),
                                caption);
        }

        @Transactional
        public OrderResponse cancelOrderFromPos(UUID tenantId, UUID orderId) {
                Order order = orderRepository.findByIdAndTenantIdForUpdate(orderId, tenantId)
                                .orElseThrow(() -> new ResourceNotFoundException(
                                                String.format("Order %s not found for tenant %s", orderId, tenantId)));
                return releaseOrderReservationInternal(order, OrderStatus.CANCELLED);
        }

        @Transactional
        public OrderResponse cancelOrExpireOrder(UUID orderId) {
                Order order = orderRepository.findByIdForUpdate(orderId)
                                .orElseThrow(() -> new ResourceNotFoundException(
                                                "Order not found with id: " + orderId));

                OrderStatus targetStatus = (order.getExpiresAt() != null
                                && !order.getExpiresAt().isAfter(OffsetDateTime.now()))
                                                ? OrderStatus.EXPIRED
                                                : OrderStatus.CANCELLED;

                return releaseOrderReservationInternal(order, targetStatus);
        }

        @Transactional
        public OrderResponse cancelOrExpireOrder(UUID orderId, OrderStatus targetStatus) {
                if (targetStatus != OrderStatus.CANCELLED && targetStatus != OrderStatus.EXPIRED) {
                        throw new IllegalArgumentException("Target status must be CANCELLED or EXPIRED");
                }
                Order order = orderRepository.findByIdForUpdate(orderId)
                                .orElseThrow(() -> new ResourceNotFoundException(
                                                "Order not found with id: " + orderId));
                return releaseOrderReservationInternal(order, targetStatus);
        }

        @Transactional(readOnly = true)
        public List<OrderResponse> listOrders(UUID tenantId, OrderStatus status) {
                Merchant merchant = merchantService.getMerchantEntity(tenantId);
                List<Order> orders = (status != null)
                                ? orderRepository.findAllByTenantIdAndStatusOrderByCreatedAtDesc(tenantId, status)
                                : orderRepository.findAllByTenantIdOrderByCreatedAtDesc(tenantId);

                return orders.stream()
                                .map(o -> OrderResponse.fromEntity(o, merchant.getCurrency()))
                                .toList();
        }

        @Transactional(readOnly = true)
        public OrderResponse getOrder(UUID tenantId, UUID orderId) {
                Merchant merchant = merchantService.getMerchantEntity(tenantId);
                Order order = orderRepository.findByIdAndTenantId(orderId, tenantId)
                                .orElseThrow(() -> new ResourceNotFoundException(
                                                String.format("Order %s not found for tenant %s", orderId, tenantId)));
                return OrderResponse.fromEntity(order, merchant.getCurrency());
        }

        private OrderResponse releaseOrderReservationInternal(Order order, OrderStatus targetStatus) {
                if (order.getStatus() != OrderStatus.PENDING) {
                        throw new ConflictException(
                                        String.format("Order %s cannot transition to %s because its current status is %s",
                                                        order.getId(), targetStatus, order.getStatus()));
                }

                UUID tenantId = order.getTenantId();
                Merchant merchant = merchantService.getMerchantEntity(tenantId);

                List<OrderItem> sortedItems = order.getItems().stream()
                                .sorted(Comparator.comparing(OrderItem::getProductId))
                                .toList();

                for (OrderItem item : sortedItems) {
                        Product product = productRepository.findByIdAndTenantIdForUpdate(item.getProductId(), tenantId)
                                        .orElseThrow(() -> new ResourceNotFoundException(
                                                        String.format("Product %s not found for tenant %s",
                                                                        item.getProductId(), tenantId)));

                        if (product.hasVariants() && item.getVariantSku() != null && !item.getVariantSku().isBlank()) {
                                product.releaseVariantStock(item.getVariantSku(), item.getQuantity());
                        } else {
                                product.releaseReservedStock(item.getQuantity());
                        }
                        productRepository.save(product);
                }

                order.setStatus(targetStatus);
                Order savedOrder = orderRepository.saveAndFlush(order);
                // Keep any previously generated slip in sync with the new CANCELLED / EXPIRED
                // status
                if (savedOrder.getSlipImagePath() != null && !savedOrder.getSlipImagePath().isBlank()) {
                        orderSlipImageService.tryGenerateAndStoreSlip(savedOrder.getTenantId(), savedOrder.getId());
                }
                return OrderResponse.fromEntity(savedOrder, merchant.getCurrency());
        }

        private Product resolveProduct(UUID tenantId, OrderItemRequest itemReq) {
                if (itemReq.getProductId() != null) {
                        return productRepository.findByIdAndTenantId(itemReq.getProductId(), tenantId)
                                        .orElseThrow(() -> new ResourceNotFoundException(
                                                        String.format("Product %s not found for tenant %s",
                                                                        itemReq.getProductId(), tenantId)));
                }
                if (itemReq.getSku() != null && !itemReq.getSku().isBlank()) {
                        String normalizedSku = itemReq.getSku().trim();
                        return productRepository.findByTenantIdAndSku(tenantId, normalizedSku)
                                        .or(() -> productRepository.findByTenantIdAndSku(tenantId,
                                                        normalizedSku.toUpperCase()))
                                        .or(() -> {
                                                List<Product> matches = productRepository.searchActiveProducts(tenantId,
                                                                normalizedSku);
                                                return matches.isEmpty() ? Optional.empty() : Optional.of(matches.get(0));
                                        })
                                        .or(() -> findProductByVariantSku(tenantId, normalizedSku))
                                        .orElseThrow(() -> new ResourceNotFoundException(
                                                        String.format("Product with SKU or name '%s' not found for tenant %s",
                                                                        normalizedSku, tenantId)));
                }
                if (itemReq.getVariantSku() != null && !itemReq.getVariantSku().isBlank()) {
                        String varSku = itemReq.getVariantSku().trim();
                        return findProductByVariantSku(tenantId, varSku)
                                        .orElseThrow(() -> new ResourceNotFoundException(
                                                        String.format("Product with variant SKU '%s' not found for tenant %s",
                                                                        varSku, tenantId)));
                }
                throw new IllegalArgumentException("Each order item must specify either productId, sku, or variantSku");
        }

        private Optional<Product> findProductByVariantSku(UUID tenantId, String variantSku) {
                if (variantSku == null || variantSku.isBlank()) {
                        return Optional.empty();
                }
                String needle = variantSku.trim();
                List<Product> all = productRepository.findAllByTenantIdOrderBySkuAsc(tenantId);
                for (Product p : all) {
                        if (p.hasVariants() && p.findVariant(needle).isPresent()) {
                                return Optional.of(p);
                        }
                }
                return Optional.empty();
        }

        private String resolveEffectiveVariantSku(Product product, OrderItemRequest itemReq) {
                if (itemReq.getVariantSku() != null && !itemReq.getVariantSku().isBlank()) {
                        return itemReq.getVariantSku().trim();
                }
                if (product.hasVariants()) {
                        if (itemReq.getSku() != null) {
                                String candidate = itemReq.getSku().trim();
                                if (product.findVariant(candidate).isPresent()) {
                                        return candidate;
                                }
                        }
                        if (product.getVariants().size() == 1) {
                                return product.getVariants().get(0).getVariantSku();
                        }
                }
                return null;
        }

        private Map<String, String> resolveEffectiveVariantAttributes(
                        Product product, String effectiveVariantSku, OrderItemRequest itemReq) {
                Map<String, String> attrs = new LinkedHashMap<>();
                if (product.hasVariants() && effectiveVariantSku != null) {
                        product.findVariant(effectiveVariantSku).ifPresent(v -> {
                                if (v.getAttributes() != null) {
                                        attrs.putAll(v.getAttributes());
                                }
                        });
                }
                if (itemReq.getVariantAttributes() != null && !itemReq.getVariantAttributes().isEmpty()) {
                        attrs.putAll(itemReq.getVariantAttributes());
                } else if (attrs.isEmpty() && product.getVariantAttributes() != null) {
                        attrs.putAll(product.getVariantAttributes());
                }
                return attrs;
        }

        private String generateOrderNumber(OffsetDateTime timestamp) {
                String datePart = ORDER_DATE_FMT.format(timestamp);
                int randomSuffix = ThreadLocalRandom.current().nextInt(100000, 1000000);
                return String.format("ORD-%s-%d", datePart, randomSuffix);
        }
}

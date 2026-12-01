package com.brlrlr.posbot.bot.service;

import com.brlrlr.posbot.bot.dto.OrderPlacementToolResult;
import com.brlrlr.posbot.bot.dto.OrderStatusToolResult;
import com.brlrlr.posbot.bot.dto.ProductStockToolResult;
import com.brlrlr.posbot.bot.dto.SkuQtyPair;
import com.brlrlr.posbot.common.exception.ResourceNotFoundException;
import com.brlrlr.posbot.order.dto.OrderItemRequest;
import com.brlrlr.posbot.order.dto.OrderResponse;
import com.brlrlr.posbot.order.entity.Order;
import com.brlrlr.posbot.order.repository.OrderRepository;
import com.brlrlr.posbot.order.service.OrderReservationService;
import com.brlrlr.posbot.pos.entity.Merchant;
import com.brlrlr.posbot.pos.entity.Product;
import com.brlrlr.posbot.pos.model.ProductVariant;
import com.brlrlr.posbot.pos.repository.ProductRepository;
import com.brlrlr.posbot.pos.service.MerchantService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

@Slf4j
@Service
@RequiredArgsConstructor
public class BotToolService {

        public static final String TOOL_SEARCH_PRODUCT_STOCK = "searchProductStock";
        public static final String TOOL_STAGE_ORDER_ITEMS = "stageOrderItems";
        public static final String TOOL_PLACE_CUSTOMER_ORDER = "placeCustomerOrder";
        public static final String TOOL_CHECK_ORDER_STATUS = "checkOrderStatus";

        private static final Set<String> GENERIC_BROWSING_WORDS = Set.of(
                        "all", "product", "products", "item", "items", "stock", "menu", "list", "have", "what");

        private final ProductRepository productRepository;
        private final OrderRepository orderRepository;
        private final OrderReservationService orderReservationService;
        private final MerchantService merchantService;

        @Transactional(readOnly = true)
        public List<ProductStockToolResult> searchProductStock(UUID tenantId, String keyword) {
                Merchant merchant = merchantService.getMerchantEntity(tenantId);
                String sanitizedKeyword = keyword != null ? keyword.trim() : "";

                List<Product> products;
                if (isGenericBrowsingKeyword(sanitizedKeyword)) {
                        products = productRepository.findAllActiveInStockByTenantId(tenantId);
                        log.info("BotToolService.searchProductStock: tenantId={}, keyword='{}' (generic browse) -> returned {} in-stock products",
                                        tenantId, sanitizedKeyword, products.size());
                } else {
                        products = productRepository.searchActiveProducts(tenantId, sanitizedKeyword);
                        if (products.isEmpty()) {
                                products = productRepository.findAllActiveInStockByTenantId(tenantId);
                                log.info("BotToolService.searchProductStock: tenantId={}, keyword='{}' matched 0 rows; fallback returned {} active in-stock products",
                                                tenantId, sanitizedKeyword, products.size());
                        } else {
                                log.info("BotToolService.searchProductStock: tenantId={}, keyword='{}' -> returned {} matching in-stock products",
                                                tenantId, sanitizedKeyword, products.size());
                        }
                }

                return products.stream()
                                .map(p -> ProductStockToolResult.fromEntity(p, merchant.getCurrency()))
                                .toList();
        }

        private boolean isGenericBrowsingKeyword(String keyword) {
                if (keyword == null || keyword.isBlank()) {
                        return true;
                }
                String lower = keyword.toLowerCase(Locale.ROOT);
                String[] tokens = lower.split("[^a-z0-9]+");
                for (String token : tokens) {
                        if (!token.isEmpty() && GENERIC_BROWSING_WORDS.contains(token)) {
                                return true;
                        }
                }
                for (String word : GENERIC_BROWSING_WORDS) {
                        if (lower.contains(word)) {
                                return true;
                        }
                }
                return false;
        }

        @Transactional
        public OrderPlacementToolResult placeCustomerOrder(
                        UUID tenantId,
                        String customerChatId,
                        String customerName,
                        List<SkuQtyPair> items) {
                return placeCustomerOrder(tenantId, customerChatId, customerName, null, null, items);
        }

        @Transactional
        public OrderPlacementToolResult placeCustomerOrder(
                        UUID tenantId,
                        String customerChatId,
                        String customerName,
                        String customerPhone,
                        String customerAddress,
                        List<SkuQtyPair> items) {
                if (items == null || items.isEmpty()) {
                        throw new IllegalArgumentException(
                                        "At least one item (SKU and quantity) is required to place an order");
                }

                List<OrderItemRequest> itemRequests = items.stream()
                                .map(pair -> OrderItemRequest.builder()
                                                .sku(pair.getSku())
                                                .variantSku(pair.getVariantSku())
                                                .variantAttributes(pair.getVariantAttributes())
                                                .quantity(pair.getQuantity())
                                                .build())
                                .toList();

                OrderResponse reservation = orderReservationService.createReservationOrder(
                                tenantId,
                                customerChatId,
                                customerName,
                                customerPhone,
                                customerAddress,
                                itemRequests);
                log.info("BotToolService.placeCustomerOrder: tenantId={}, chatId={}, customerName={}, customerPhone={}, orderNumber={}, totalAmount={}",
                                tenantId, customerChatId, customerName, customerPhone, reservation.getOrderNumber(),
                                reservation.getTotalAmount());
                return OrderPlacementToolResult.fromOrderResponse(reservation);
        }

        @Transactional(readOnly = true)
        public List<SkuQtyPair> validateAndNormalizeOrderItems(UUID tenantId, Map<String, Object> args) {
                Map<String, Object> safeArgs = args != null ? args : Map.of();
                List<SkuQtyPair> parsedItems = parseSkuQtyItems(safeArgs.get("items"));
                if (parsedItems.isEmpty()) {
                        throw new IllegalArgumentException(
                                        "At least one item (SKU and quantity) is required to place an order");
                }

                Map<String, Product> resolvedProducts = new LinkedHashMap<>();
                Map<String, SkuQtyPair> linePairs = new LinkedHashMap<>();

                for (SkuQtyPair pair : parsedItems) {
                        if (pair.getQuantity() == null || pair.getQuantity() <= 0) {
                                throw new IllegalArgumentException("Item quantity must be at least 1");
                        }
                        if (pair.getSku() == null || pair.getSku().isBlank()) {
                                throw new IllegalArgumentException("Each order item must specify a SKU");
                        }
                        String candidateSku = pair.getSku().trim();
                        String resolvedVariantSku = pair.getVariantSku();
                        Map<String, String> resolvedAttrs = pair.getVariantAttributes() != null
                                        ? new LinkedHashMap<>(pair.getVariantAttributes())
                                        : new LinkedHashMap<>();

                        Product product = productRepository.findByTenantIdAndSku(tenantId, candidateSku)
                                        .or(() -> productRepository.findByTenantIdAndSku(tenantId,
                                                        candidateSku.toUpperCase(Locale.ROOT)))
                                        .or(() -> findProductByVariantSku(tenantId, candidateSku))
                                        .or(() -> {
                                                List<Product> matches = productRepository.searchActiveProducts(tenantId,
                                                                candidateSku);
                                                if (matches.size() > 1) {
                                                        String options = matches.stream()
                                                                        .map(m -> String.format("%s (%s - %s: %s)",
                                                                                        m.getName(),
                                                                                        m.getSku(),
                                                                                        m.getVariantAttributes() != null
                                                                                                        && !m.getVariantAttributes()
                                                                                                                        .isEmpty()
                                                                                                                                        ? m.getVariantAttributes()
                                                                                                                                                        .toString()
                                                                                                                                        : "Standard",
                                                                                        m.getPrice().toPlainString()))
                                                                        .reduce((a, b) -> a + ", " + b)
                                                                        .orElse("");
                                                        throw new IllegalArgumentException(
                                                                        "Multiple product variants found for '"
                                                                                        + candidateSku
                                                                                        + "'. Please specify your preferred option: "
                                                                                        + options);
                                                }
                                                return matches.isEmpty() ? Optional.empty() : Optional.of(matches.get(0));
                                        })
                                        .orElseThrow(() -> new ResourceNotFoundException(
                                                        String.format("Product with SKU or name '%s' not found",
                                                                        candidateSku)));

                        if (!Boolean.TRUE.equals(product.getIsActive())) {
                                throw new IllegalArgumentException(
                                                "Product SKU '" + product.getSku() + "' is not active");
                        }

                        // If candidateSku matched a leaf variant directly
                        if (product.hasVariants()) {
                                if (product.findVariant(candidateSku).isPresent()) {
                                        resolvedVariantSku = candidateSku;
                                } else if (resolvedVariantSku == null && product.getVariants().size() == 1) {
                                        resolvedVariantSku = product.getVariants().get(0).getVariantSku();
                                }
                                if (resolvedVariantSku != null) {
                                        product.findVariant(resolvedVariantSku).ifPresent(v -> {
                                                if (v.getAttributes() != null) {
                                                        resolvedAttrs.putAll(v.getAttributes());
                                                }
                                        });
                                }
                        }

                        // Distinct lineKey per variant ensures different variants are NEVER merged!
                        String lineKey = product.getId() + "#"
                                        + (resolvedVariantSku != null ? resolvedVariantSku : product.getSku());
                        resolvedProducts.put(lineKey, product);

                        SkuQtyPair existing = linePairs.get(lineKey);
                        if (existing == null) {
                                linePairs.put(lineKey, SkuQtyPair.builder()
                                                .sku(product.getSku())
                                                .variantSku(resolvedVariantSku)
                                                .variantAttributes(resolvedAttrs.isEmpty() ? null : resolvedAttrs)
                                                .quantity(pair.getQuantity())
                                                .build());
                        } else {
                                existing.setQuantity(existing.getQuantity() + pair.getQuantity());
                        }
                }

                List<SkuQtyPair> normalized = new ArrayList<>();
                for (Map.Entry<String, SkuQtyPair> entry : linePairs.entrySet()) {
                        Product product = resolvedProducts.get(entry.getKey());
                        SkuQtyPair item = entry.getValue();
                        int requestedQty = item.getQuantity();

                        if (product.hasVariants() && item.getVariantSku() != null) {
                                Optional<ProductVariant> optV = product.findVariant(item.getVariantSku());
                                if (optV.isPresent()) {
                                        int avail = optV.get().getAvailableStock();
                                        if (avail < requestedQty) {
                                                throw new IllegalArgumentException(String.format(
                                                                "Insufficient available stock for variant '%s': requested=%d, available=%d",
                                                                item.getVariantSku(), requestedQty, avail));
                                        }
                                }
                        } else {
                                if (product.getAvailableStock() < requestedQty) {
                                        throw new IllegalArgumentException(String.format(
                                                        "Insufficient available stock for SKU '%s': requested=%d, available=%d",
                                                        product.getSku(), requestedQty, product.getAvailableStock()));
                                }
                        }
                        normalized.add(item);
                }
                return normalized;
        }

        @Transactional(readOnly = true)
        public OrderStatusToolResult checkOrderStatus(UUID tenantId, String orderNumber) {
                Merchant merchant = merchantService.getMerchantEntity(tenantId);
                if (orderNumber == null || orderNumber.isBlank()) {
                        throw new IllegalArgumentException("orderNumber is required");
                }

                Order order = orderRepository.findByTenantIdAndOrderNumberIgnoreCase(tenantId, orderNumber.trim())
                                .orElseThrow(() -> new ResourceNotFoundException(
                                                String.format("Order '%s' not found for tenant %s", orderNumber.trim(),
                                                                tenantId)));

                log.info("BotToolService.checkOrderStatus: tenantId={}, orderNumber={}, status={}",
                                tenantId, order.getOrderNumber(), order.getStatus());

                OrderResponse orderResponse = OrderResponse.fromEntity(order, merchant.getCurrency());
                return OrderStatusToolResult.fromOrderResponse(orderResponse);
        }

        public Map<String, Object> executeToolCall(
                        UUID tenantId,
                        String customerChatId,
                        String customerName,
                        String functionName,
                        Map<String, Object> args) {
                Map<String, Object> safeArgs = args != null ? args : Map.of();
                Map<String, Object> result = new LinkedHashMap<>();

                log.info("BotToolService.executeToolCall invoked: tenantId={}, toolName={}, args={}",
                                tenantId, functionName, safeArgs);

                try {
                        switch (functionName) {
                                case TOOL_SEARCH_PRODUCT_STOCK -> {
                                        String keyword = safeArgs.get("keyword") != null
                                                        ? String.valueOf(safeArgs.get("keyword"))
                                                        : "";
                                        List<ProductStockToolResult> products = searchProductStock(tenantId, keyword);
                                        result.put("success", true);
                                        result.put("keyword", keyword);
                                        result.put("count", products.size());
                                        result.put("products", products);
                                }
                                case TOOL_STAGE_ORDER_ITEMS, TOOL_PLACE_CUSTOMER_ORDER -> {
                                        List<SkuQtyPair> items = parseSkuQtyItems(safeArgs.get("items"));
                                        String resolvedName = safeArgs.get("customerName") != null
                                                        && !String.valueOf(safeArgs.get("customerName")).isBlank()
                                                                        ? String.valueOf(safeArgs.get("customerName"))
                                                                        : customerName;
                                        String resolvedPhone = safeArgs.get("customerPhone") != null
                                                        && !String.valueOf(safeArgs.get("customerPhone")).isBlank()
                                                                        ? String.valueOf(safeArgs.get("customerPhone"))
                                                                        : null;
                                        String resolvedAddress = safeArgs.get("customerAddress") != null
                                                        && !String.valueOf(safeArgs.get("customerAddress")).isBlank()
                                                                        ? String.valueOf(
                                                                                        safeArgs.get("customerAddress"))
                                                                        : null;
                                        OrderPlacementToolResult orderResult = placeCustomerOrder(
                                                        tenantId,
                                                        customerChatId,
                                                        resolvedName,
                                                        resolvedPhone,
                                                        resolvedAddress,
                                                        items);
                                        result.put("success", true);
                                        result.put("order", orderResult);
                                }
                                case TOOL_CHECK_ORDER_STATUS -> {
                                        String orderNumber = safeArgs.get("orderNumber") != null
                                                        ? String.valueOf(safeArgs.get("orderNumber"))
                                                        : "";
                                        OrderStatusToolResult statusResult = checkOrderStatus(tenantId, orderNumber);
                                        result.put("success", true);
                                        result.put("order", statusResult);
                                }
                                default -> {
                                        result.put("success", false);
                                        result.put("error", "Unsupported tool function: " + functionName);
                                }
                        }
                } catch (Exception ex) {
                        log.warn("BotToolService.executeToolCall failed: tenantId={}, toolName={}, error={}",
                                        tenantId, functionName, ex.getMessage());
                        result.put("success", false);
                        result.put("error", ex.getMessage());
                }
                return result;
        }

        public List<Map<String, Object>> getFunctionDeclarations() {
                Map<String, Object> searchStockDecl = Map.of(
                                "name", TOOL_SEARCH_PRODUCT_STOCK,
                                "description",
                                "Search active in-stock products in the seller's catalog and return SKU, MMK price, and available_stock (total_stock - reserved_stock). Pass empty string or 'all' to list all available products.",
                                "parameters", Map.of(
                                                "type", "OBJECT",
                                                "properties", Map.of(
                                                                "keyword", Map.of(
                                                                                "type", "STRING",
                                                                                "description",
                                                                                "Product name or SKU keyword to search for. Pass empty string to list all active in-stock products."))));

                Map<String, Object> stageOrderDecl = Map.of(
                                "name", TOOL_STAGE_ORDER_ITEMS,
                                "description",
                                "Stage one or more unambiguous customer order items in the Redis checkout session so the bot can prompt the buyer step-by-step for Name, Phone Number, and Delivery Address before locking stock.",
                                "parameters", Map.of(
                                                "type", "OBJECT",
                                                "properties", Map.of(
                                                                "items", Map.of(
                                                                                "type", "ARRAY",
                                                                                "description",
                                                                                "JSON array of all requested SKU and quantity pairs: [{\"sku\": \"...\", \"quantity\": 2}, ...]",
                                                                                "items", Map.of(
                                                                                                "type", "OBJECT",
                                                                                                "properties", Map.of(
                                                                                                                "sku",
                                                                                                                Map.of("type", "STRING",
                                                                                                                                "description",
                                                                                                                                "Exact product SKU"),
                                                                                                                "quantity",
                                                                                                                Map.of("type", "INTEGER",
                                                                                                                                "description",
                                                                                                                                "Quantity to order (must be >= 1)")),
                                                                                                "required",
                                                                                                List.of("sku", "quantity")))),
                                                "required", List.of("items")));

                Map<String, Object> checkStatusDecl = Map.of(
                                "name", TOOL_CHECK_ORDER_STATUS,
                                "description",
                                "Check the current lifecycle status (PENDING, CONFIRMED, CANCELLED, EXPIRED) of an order by its order_number.",
                                "parameters", Map.of(
                                                "type", "OBJECT",
                                                "properties", Map.of(
                                                                "orderNumber", Map.of(
                                                                                "type", "STRING",
                                                                                "description",
                                                                                "The order number (e.g. ORD-20261104-123456)")),
                                                "required", List.of("orderNumber")));

                return List.of(searchStockDecl, stageOrderDecl, checkStatusDecl);
        }

        private List<SkuQtyPair> parseSkuQtyItems(Object rawItems) {
                if (!(rawItems instanceof List<?> list)) {
                        throw new IllegalArgumentException("items must be a non-empty array of {sku, quantity}");
                }
                List<SkuQtyPair> result = new ArrayList<>();
                for (Object elem : list) {
                        if (elem instanceof SkuQtyPair pair) {
                                result.add(pair);
                        } else if (elem instanceof Map<?, ?> map) {
                                Object skuObj = map.get("sku");
                                Object qtyObj = map.get("quantity");
                                String sku = skuObj != null ? String.valueOf(skuObj).trim() : null;
                                Integer qty = qtyObj instanceof Number n
                                                ? n.intValue()
                                                : (qtyObj != null ? Integer.parseInt(String.valueOf(qtyObj)) : null);

                                Object varSkuObj = map.get("variantSku") != null ? map.get("variantSku")
                                                : map.get("variant_sku");
                                String variantSku = varSkuObj != null && !String.valueOf(varSkuObj).isBlank()
                                                ? String.valueOf(varSkuObj).trim()
                                                : null;

                                Map<String, String> attrs = new LinkedHashMap<>();
                                Object attrObj = map.get("variantAttributes") != null ? map.get("variantAttributes")
                                                : map.get("variant_attributes");
                                if (attrObj instanceof Map<?, ?> attrMap) {
                                        for (Map.Entry<?, ?> e : attrMap.entrySet()) {
                                                if (e.getKey() != null && e.getValue() != null) {
                                                        attrs.put(String.valueOf(e.getKey()).trim(),
                                                                        String.valueOf(e.getValue()).trim());
                                                }
                                        }
                                }

                                result.add(SkuQtyPair.builder()
                                                .sku(sku)
                                                .variantSku(variantSku)
                                                .variantAttributes(attrs.isEmpty() ? null : attrs)
                                                .quantity(qty)
                                                .build());
                        }
                }
                return result;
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
}

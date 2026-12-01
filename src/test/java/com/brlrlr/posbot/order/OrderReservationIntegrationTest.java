package com.brlrlr.posbot.order;

import com.brlrlr.posbot.order.dto.CreateReservationOrderRequest;
import com.brlrlr.posbot.order.dto.OrderItemRequest;
import com.brlrlr.posbot.order.entity.Order;
import com.brlrlr.posbot.order.repository.OrderRepository;
import com.brlrlr.posbot.order.scheduler.OrderReservationExpiryScheduler;
import com.brlrlr.posbot.pos.dto.CreateMerchantRequest;
import com.brlrlr.posbot.pos.dto.CreateProductRequest;
import com.brlrlr.posbot.pos.model.ProductVariant;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class OrderReservationIntegrationTest {

        @Autowired
        private MockMvc mockMvc;

        @Autowired
        private ObjectMapper objectMapper;

        @Autowired
        private OrderRepository orderRepository;

        @Autowired
        private OrderReservationExpiryScheduler expiryScheduler;

        @Test
        @DisplayName("Full Order Lifecycle: Reserve -> Zero-Oversell Check -> Confirm -> Cancel -> Auto-Expire")
        void shouldHandleAtomicStockReservationConfirmationCancellationAndExpiration() throws Exception {
                // 1. Setup Merchant and 2 Products
                CreateMerchantRequest merchantReq = CreateMerchantRequest.builder()
                                .name("Mandalay Coffee Roasters")
                                .currency("MMK")
                                .build();

                MvcResult merchantRes = mockMvc.perform(post("/api/v1/pos/merchants")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(merchantReq)))
                                .andExpect(status().isCreated())
                                .andReturn();

                UUID tenantId = UUID.fromString(
                                objectMapper.readTree(merchantRes.getResponse().getContentAsString()).at("/data/id")
                                                .asText());

                // Product A: total_stock = 20, price = 10,000 MMK
                MvcResult prodARes = mockMvc.perform(post("/api/v1/pos/products")
                                .header("X-Tenant-Id", tenantId.toString())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(CreateProductRequest.builder()
                                                .sku("DRIP-001")
                                                .name("Drip Coffee Box (10 Sachets)")
                                                .price(new BigDecimal("10000.00"))
                                                .initialStock(20)
                                                .build())))
                                .andExpect(status().isCreated())
                                .andReturn();
                UUID productAId = UUID.fromString(
                                objectMapper.readTree(prodARes.getResponse().getContentAsString()).at("/data/id")
                                                .asText());

                // Product B: total_stock = 10, price = 25,000 MMK
                MvcResult prodBRes = mockMvc.perform(post("/api/v1/pos/products")
                                .header("X-Tenant-Id", tenantId.toString())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(CreateProductRequest.builder()
                                                .sku("BEAN-002")
                                                .name("Specialty Whole Bean 500g")
                                                .price(new BigDecimal("25000.00"))
                                                .initialStock(10)
                                                .build())))
                                .andExpect(status().isCreated())
                                .andReturn();
                UUID productBId = UUID.fromString(
                                objectMapper.readTree(prodBRes.getResponse().getContentAsString()).at("/data/id")
                                                .asText());

                // 2. Create Reservation Order #1 (5x DRIP-001 + 2x BEAN-002 = 100,000 MMK)
                CreateReservationOrderRequest order1Req = CreateReservationOrderRequest.builder()
                                .customerChatId("99887766")
                                .customerName("Aung Aung")
                                .customerPhone("09777888999")
                                .customerAddress("No. 15, Strand Road, Mandalay")
                                .items(List.of(
                                                OrderItemRequest.builder().productId(productAId).quantity(5).build(),
                                                OrderItemRequest.builder().sku("BEAN-002").quantity(2).build()))
                                .build();

                MvcResult order1Res = mockMvc.perform(post("/api/v1/pos/orders")
                                .header("X-Tenant-Id", tenantId.toString())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(order1Req)))
                                .andExpect(status().isCreated())
                                .andExpect(jsonPath("$.data.status").value("PENDING"))
                                .andExpect(jsonPath("$.data.customerName").value("Aung Aung"))
                                .andExpect(jsonPath("$.data.customerPhone").value("09777888999"))
                                .andExpect(jsonPath("$.data.customerAddress").value("No. 15, Strand Road, Mandalay"))
                                .andExpect(jsonPath("$.data.totalAmount").value(100000.00))
                                .andExpect(jsonPath("$.data.expiresAt").isNotEmpty())
                                .andExpect(jsonPath("$.data.items.length()").value(2))
                                .andReturn();

                JsonNode order1Node = objectMapper.readTree(order1Res.getResponse().getContentAsString()).get("data");
                UUID order1Id = UUID.fromString(order1Node.get("id").asText());
                OffsetDateTime expiresAt = OffsetDateTime.parse(order1Node.get("expiresAt").asText());
                assertThat(expiresAt).isAfter(OffsetDateTime.now().plusMinutes(14));

                // Verify Product A stock: total=20, reserved=5, available=15
                mockMvc.perform(get("/api/v1/pos/products/{id}", productAId)
                                .header("X-Tenant-Id", tenantId.toString()))
                                .andExpect(status().isOk())
                                .andExpect(jsonPath("$.data.totalStock").value(20))
                                .andExpect(jsonPath("$.data.reservedStock").value(5))
                                .andExpect(jsonPath("$.data.availableStock").value(15));

                // 3. Zero-Oversell Check: Attempting to reserve 9 more of BEAN-002 (only 8
                // available) must fail with 400
                CreateReservationOrderRequest oversellReq = CreateReservationOrderRequest.builder()
                                .customerChatId("11223344")
                                .customerName("Su Su")
                                .items(List.of(
                                                OrderItemRequest.builder().productId(productBId).quantity(9).build()))
                                .build();

                mockMvc.perform(post("/api/v1/pos/orders")
                                .header("X-Tenant-Id", tenantId.toString())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(oversellReq)))
                                .andExpect(status().isBadRequest())
                                .andExpect(jsonPath("$.success").value(false));

                // Verify Product B reserved_stock is still 2 (available=8)
                mockMvc.perform(get("/api/v1/pos/products/{id}", productBId)
                                .header("X-Tenant-Id", tenantId.toString()))
                                .andExpect(status().isOk())
                                .andExpect(jsonPath("$.data.totalStock").value(10))
                                .andExpect(jsonPath("$.data.reservedStock").value(2))
                                .andExpect(jsonPath("$.data.availableStock").value(8));

                // 4. List PENDING orders via Seller POS endpoint
                mockMvc.perform(get("/api/v1/pos/orders")
                                .header("X-Tenant-Id", tenantId.toString())
                                .param("status", "PENDING"))
                                .andExpect(status().isOk())
                                .andExpect(jsonPath("$.data.length()").value(1))
                                .andExpect(jsonPath("$.data[0].id").value(order1Id.toString()));

                // 5. Confirm Order #1 from POS -> permanently deducts total_stock and clears
                // reserved_stock
                mockMvc.perform(post("/api/v1/pos/orders/{orderId}/confirm", order1Id)
                                .header("X-Tenant-Id", tenantId.toString()))
                                .andExpect(status().isOk())
                                .andExpect(jsonPath("$.data.status").value("CONFIRMED"))
                                .andExpect(jsonPath("$.data.expiresAt").doesNotExist());

                // Verify Product A stock after confirmation: total=15, reserved=0, available=15
                mockMvc.perform(get("/api/v1/pos/products/{id}", productAId)
                                .header("X-Tenant-Id", tenantId.toString()))
                                .andExpect(status().isOk())
                                .andExpect(jsonPath("$.data.totalStock").value(15))
                                .andExpect(jsonPath("$.data.reservedStock").value(0))
                                .andExpect(jsonPath("$.data.availableStock").value(15));

                // Re-confirming an already confirmed order must fail with 409 Conflict
                mockMvc.perform(post("/api/v1/pos/orders/{orderId}/confirm", order1Id)
                                .header("X-Tenant-Id", tenantId.toString()))
                                .andExpect(status().isConflict());

                // 6. Create Reservation Order #2 (4x DRIP-001) and Cancel it from POS
                CreateReservationOrderRequest order2Req = CreateReservationOrderRequest.builder()
                                .customerChatId("55667788")
                                .customerName("Kyaw Kyaw")
                                .items(List.of(
                                                OrderItemRequest.builder().productId(productAId).quantity(4).build()))
                                .build();

                MvcResult order2Res = mockMvc.perform(post("/api/v1/pos/orders")
                                .header("X-Tenant-Id", tenantId.toString())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(order2Req)))
                                .andExpect(status().isCreated())
                                .andReturn();
                UUID order2Id = UUID.fromString(
                                objectMapper.readTree(order2Res.getResponse().getContentAsString()).at("/data/id")
                                                .asText());

                // Before cancel: total=15, reserved=4, available=11
                mockMvc.perform(get("/api/v1/pos/products/{id}", productAId)
                                .header("X-Tenant-Id", tenantId.toString()))
                                .andExpect(jsonPath("$.data.totalStock").value(15))
                                .andExpect(jsonPath("$.data.reservedStock").value(4))
                                .andExpect(jsonPath("$.data.availableStock").value(11));

                // Cancel Order #2
                mockMvc.perform(post("/api/v1/pos/orders/{orderId}/cancel", order2Id)
                                .header("X-Tenant-Id", tenantId.toString()))
                                .andExpect(status().isOk())
                                .andExpect(jsonPath("$.data.status").value("CANCELLED"));

                // After cancel: total=15, reserved=0, available=15
                mockMvc.perform(get("/api/v1/pos/products/{id}", productAId)
                                .header("X-Tenant-Id", tenantId.toString()))
                                .andExpect(jsonPath("$.data.totalStock").value(15))
                                .andExpect(jsonPath("$.data.reservedStock").value(0))
                                .andExpect(jsonPath("$.data.availableStock").value(15));

                // 7. Create Reservation Order #3 (3x BEAN-002), backdate expiresAt, and verify
                // @Scheduled expiry job
                CreateReservationOrderRequest order3Req = CreateReservationOrderRequest.builder()
                                .customerChatId("44332211")
                                .customerName("Mya Mya")
                                .items(List.of(
                                                OrderItemRequest.builder().productId(productBId).quantity(3).build()))
                                .build();

                MvcResult order3Res = mockMvc.perform(post("/api/v1/pos/orders")
                                .header("X-Tenant-Id", tenantId.toString())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(order3Req)))
                                .andExpect(status().isCreated())
                                .andReturn();
                UUID order3Id = UUID.fromString(
                                objectMapper.readTree(order3Res.getResponse().getContentAsString()).at("/data/id")
                                                .asText());

                // Product B currently has total=8, reserved=3, available=5
                mockMvc.perform(get("/api/v1/pos/products/{id}", productBId)
                                .header("X-Tenant-Id", tenantId.toString()))
                                .andExpect(jsonPath("$.data.totalStock").value(8))
                                .andExpect(jsonPath("$.data.reservedStock").value(3))
                                .andExpect(jsonPath("$.data.availableStock").value(5));

                // Simulate expiration by setting expires_at to 1 minute in the past
                Order order3Entity = orderRepository.findById(order3Id).orElseThrow();
                order3Entity.setExpiresAt(OffsetDateTime.now().minusMinutes(1));
                orderRepository.saveAndFlush(order3Entity);

                // Trigger the scheduled job
                int expiredCount = expiryScheduler.expireOverdueReservations();
                assertThat(expiredCount).isEqualTo(1);

                // Verify Order #3 status is EXPIRED and Product B reserved_stock is back to 0
                // (available=8)
                mockMvc.perform(get("/api/v1/pos/orders/{orderId}", order3Id)
                                .header("X-Tenant-Id", tenantId.toString()))
                                .andExpect(status().isOk())
                                .andExpect(jsonPath("$.data.status").value("EXPIRED"));

                mockMvc.perform(get("/api/v1/pos/products/{id}", productBId)
                                .header("X-Tenant-Id", tenantId.toString()))
                                .andExpect(jsonPath("$.data.totalStock").value(8))
                                .andExpect(jsonPath("$.data.reservedStock").value(0))
                                .andExpect(jsonPath("$.data.availableStock").value(8));
        }

        @Test
        @DisplayName("Hierarchical Leaf Variant Stock & Separate Order Lines per Variant Combination")
        void shouldHandleHierarchicalLeafVariantStockAndSeparateOrderLines() throws Exception {
                // 1. Setup Merchant
                CreateMerchantRequest merchantReq = CreateMerchantRequest.builder()
                                .name("Yangon Apparel House")
                                .currency("MMK")
                                .build();

                MvcResult merchantRes = mockMvc.perform(post("/api/v1/pos/merchants")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(merchantReq)))
                                .andExpect(status().isCreated())
                                .andReturn();

                UUID tenantId = UUID.fromString(
                                objectMapper.readTree(merchantRes.getResponse().getContentAsString()).at("/data/id")
                                                .asText());

                // 2. Create Product with 2 leaf variants
                // Variant 1: SHIRT-BLACK-M (stock=10)
                // Variant 2: SHIRT-WHITE-L (stock=5)
                ProductVariant leaf1 = ProductVariant.builder()
                                .variantSku("SHIRT-BLACK-M")
                                .attributes(Map.of("Color", "Black", "Size", "M"))
                                .totalStock(10)
                                .reservedStock(0)
                                .build();

                ProductVariant leaf2 = ProductVariant.builder()
                                .variantSku("SHIRT-WHITE-L")
                                .attributes(Map.of("Color", "White", "Size", "L"))
                                .totalStock(5)
                                .reservedStock(0)
                                .build();

                CreateProductRequest createProdReq = CreateProductRequest.builder()
                                .sku("SHIRT-001")
                                .name("Premium Linen Casual Shirt")
                                .category("Clothing")
                                .price(new BigDecimal("25000.00"))
                                .variants(List.of(leaf1, leaf2))
                                .build();

                MvcResult prodRes = mockMvc.perform(post("/api/v1/pos/products")
                                .header("X-Tenant-Id", tenantId.toString())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(createProdReq)))
                                .andExpect(status().isCreated())
                                .andExpect(jsonPath("$.data.sku").value("SHIRT-001"))
                                .andExpect(jsonPath("$.data.totalStock").value(15))
                                .andExpect(jsonPath("$.data.reservedStock").value(0))
                                .andExpect(jsonPath("$.data.availableStock").value(15))
                                .andExpect(jsonPath("$.data.variants.length()").value(2))
                                .andReturn();

                UUID productId = UUID.fromString(
                                objectMapper.readTree(prodRes.getResponse().getContentAsString()).at("/data/id")
                                                .asText());

                // 3. Buyer orders 1x SHIRT-BLACK-M and 2x SHIRT-WHITE-L in the same checkout
                CreateReservationOrderRequest reservationReq = CreateReservationOrderRequest.builder()
                                .customerChatId("99887766")
                                .customerName("Ko Thiha")
                                .customerPhone("09123456789")
                                .customerAddress("Kamayut, Yangon")
                                .items(List.of(
                                                OrderItemRequest.builder()
                                                                .sku("SHIRT-001")
                                                                .variantSku("SHIRT-BLACK-M")
                                                                .quantity(1)
                                                                .build(),
                                                OrderItemRequest.builder()
                                                                .sku("SHIRT-001")
                                                                .variantSku("SHIRT-WHITE-L")
                                                                .quantity(2)
                                                                .build()))
                                .build();

                MvcResult orderRes = mockMvc.perform(post("/api/v1/pos/orders")
                                .header("X-Tenant-Id", tenantId.toString())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(reservationReq)))
                                .andExpect(status().isCreated())
                                .andExpect(jsonPath("$.data.status").value("PENDING"))
                                .andExpect(jsonPath("$.data.totalAmount").value(75000.00))
                                .andExpect(jsonPath("$.data.items.length()").value(2))
                                .andExpect(jsonPath("$.data.items[0].variantSku").value("SHIRT-BLACK-M"))
                                .andExpect(jsonPath("$.data.items[0].quantity").value(1))
                                .andExpect(jsonPath("$.data.items[0].subtotal").value(25000.00))
                                .andExpect(jsonPath("$.data.items[1].variantSku").value("SHIRT-WHITE-L"))
                                .andExpect(jsonPath("$.data.items[1].quantity").value(2))
                                .andExpect(jsonPath("$.data.items[1].subtotal").value(50000.00))
                                .andReturn();

                UUID orderId = UUID.fromString(
                                objectMapper.readTree(orderRes.getResponse().getContentAsString()).at("/data/id")
                                                .asText());

                // 4. Verify stock locking at both Leaf Variant level and Parent Product level
                mockMvc.perform(get("/api/v1/pos/products/{id}", productId)
                                .header("X-Tenant-Id", tenantId.toString()))
                                .andExpect(status().isOk())
                                .andExpect(jsonPath("$.data.totalStock").value(15))
                                .andExpect(jsonPath("$.data.reservedStock").value(3))
                                .andExpect(jsonPath("$.data.availableStock").value(12))
                                .andExpect(jsonPath("$.data.variants[0].variantSku").value("SHIRT-BLACK-M"))
                                .andExpect(jsonPath("$.data.variants[0].totalStock").value(10))
                                .andExpect(jsonPath("$.data.variants[0].reservedStock").value(1))
                                .andExpect(jsonPath("$.data.variants[0].available_stock").value(9))
                                .andExpect(jsonPath("$.data.variants[1].variantSku").value("SHIRT-WHITE-L"))
                                .andExpect(jsonPath("$.data.variants[1].totalStock").value(5))
                                .andExpect(jsonPath("$.data.variants[1].reservedStock").value(2))
                                .andExpect(jsonPath("$.data.variants[1].available_stock").value(3));

                // 5. Try to oversell SHIRT-WHITE-L (attempt to reserve 4 when only 3 are available)
                CreateReservationOrderRequest oversellReq = CreateReservationOrderRequest.builder()
                                .customerChatId("112233")
                                .customerName("Greedy Buyer")
                                .items(List.of(
                                                OrderItemRequest.builder()
                                                                .sku("SHIRT-001")
                                                                .variantSku("SHIRT-WHITE-L")
                                                                .quantity(4)
                                                                .build()))
                                .build();

                mockMvc.perform(post("/api/v1/pos/orders")
                                .header("X-Tenant-Id", tenantId.toString())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(oversellReq)))
                                .andExpect(status().isBadRequest());

                // 6. Confirm Order from POS -> Leaf totalStock is deducted, reservedStock cleared
                mockMvc.perform(post("/api/v1/pos/orders/{orderId}/confirm", orderId)
                                .header("X-Tenant-Id", tenantId.toString()))
                                .andExpect(status().isOk())
                                .andExpect(jsonPath("$.data.status").value("CONFIRMED"));

                mockMvc.perform(get("/api/v1/pos/products/{id}", productId)
                                .header("X-Tenant-Id", tenantId.toString()))
                                .andExpect(status().isOk())
                                .andExpect(jsonPath("$.data.totalStock").value(12))
                                .andExpect(jsonPath("$.data.reservedStock").value(0))
                                .andExpect(jsonPath("$.data.availableStock").value(12))
                                .andExpect(jsonPath("$.data.variants[0].totalStock").value(9))
                                .andExpect(jsonPath("$.data.variants[0].reservedStock").value(0))
                                .andExpect(jsonPath("$.data.variants[0].available_stock").value(9))
                                .andExpect(jsonPath("$.data.variants[1].totalStock").value(3))
                                .andExpect(jsonPath("$.data.variants[1].reservedStock").value(0))
                                .andExpect(jsonPath("$.data.variants[1].available_stock").value(3));

                // 7. Verify Order Slip PNG is accessible
                mockMvc.perform(get("/api/v1/pos/orders/{orderId}/slip-image", orderId)
                                .header("X-Tenant-Id", tenantId.toString()))
                                .andExpect(status().isOk())
                                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.content()
                                                .contentType(MediaType.IMAGE_PNG));

                // 8. Test cancellation with variants: reserve 2x SHIRT-BLACK-M, then cancel
                CreateReservationOrderRequest cancelTestReq = CreateReservationOrderRequest.builder()
                                .customerChatId("556677")
                                .customerName("Indecisive Buyer")
                                .items(List.of(
                                                OrderItemRequest.builder()
                                                                .sku("SHIRT-001")
                                                                .variantSku("SHIRT-BLACK-M")
                                                                .quantity(2)
                                                                .build()))
                                .build();

                MvcResult cancelOrderRes = mockMvc.perform(post("/api/v1/pos/orders")
                                .header("X-Tenant-Id", tenantId.toString())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(cancelTestReq)))
                                .andExpect(status().isCreated())
                                .andReturn();

                UUID cancelOrderId = UUID.fromString(
                                objectMapper.readTree(cancelOrderRes.getResponse().getContentAsString()).at("/data/id")
                                                .asText());

                // Assert reserved
                mockMvc.perform(get("/api/v1/pos/products/{id}", productId)
                                .header("X-Tenant-Id", tenantId.toString()))
                                .andExpect(jsonPath("$.data.variants[0].reservedStock").value(2))
                                .andExpect(jsonPath("$.data.reservedStock").value(2));

                // Cancel the order
                mockMvc.perform(post("/api/v1/pos/orders/{orderId}/cancel", cancelOrderId)
                                .header("X-Tenant-Id", tenantId.toString()))
                                .andExpect(status().isOk())
                                .andExpect(jsonPath("$.data.status").value("CANCELLED"));

                // Assert released back
                mockMvc.perform(get("/api/v1/pos/products/{id}", productId)
                                .header("X-Tenant-Id", tenantId.toString()))
                                .andExpect(jsonPath("$.data.totalStock").value(12))
                                .andExpect(jsonPath("$.data.reservedStock").value(0))
                                .andExpect(jsonPath("$.data.availableStock").value(12))
                                .andExpect(jsonPath("$.data.variants[0].totalStock").value(9))
                                .andExpect(jsonPath("$.data.variants[0].reservedStock").value(0))
                                .andExpect(jsonPath("$.data.variants[0].available_stock").value(9));
        }
}

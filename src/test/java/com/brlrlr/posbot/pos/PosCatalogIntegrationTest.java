package com.brlrlr.posbot.pos;

import com.brlrlr.posbot.pos.dto.CreateMerchantRequest;
import com.brlrlr.posbot.pos.dto.CreateProductRequest;
import com.brlrlr.posbot.pos.dto.UpdateMerchantRequest;
import com.brlrlr.posbot.pos.dto.UpdateMerchantStatusRequest;
import com.brlrlr.posbot.pos.dto.UpdateMerchantTokenRequest;
import com.brlrlr.posbot.pos.dto.UpdateProductRequest;
import com.brlrlr.posbot.security.dto.AdminLoginRequest;
import com.brlrlr.posbot.security.dto.MerchantLoginRequest;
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
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class PosCatalogIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    @DisplayName("Create a merchant, set up 3 MMK products, update stock/price with optimistic locking, and list catalog")
    void shouldCreateMerchantSetupThreeProductsAndVerifyStockAndOptimisticLocking() throws Exception {
        // 1. Create a Merchant (defaults to MMK)
        CreateMerchantRequest merchantReq = CreateMerchantRequest.builder()
                .name("Yangon Tea & Snacks Store")
                .telegramBotToken("123456:ABC-DEF1234ghIkl-zyx57W2v1u123ew11")
                .build();

        MvcResult merchantResult = mockMvc.perform(post("/api/v1/pos/merchants")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(merchantReq)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.name").value("Yangon Tea & Snacks Store"))
                .andExpect(jsonPath("$.data.currency").value("MMK"))
                .andReturn();

        JsonNode merchantJson = objectMapper.readTree(merchantResult.getResponse().getContentAsString());
        UUID tenantId = UUID.fromString(merchantJson.at("/data/id").asText());

        // 2. Create 3 Products with initial stock and MMK prices
        CreateProductRequest product1 = CreateProductRequest.builder()
                .sku("TEA-001")
                .name("Myanmar Royal Teamix (30 Packs)")
                .price(new BigDecimal("8500.00"))
                .initialStock(50)
                .build();

        CreateProductRequest product2 = CreateProductRequest.builder()
                .sku("SNK-002")
                .name("Lahpet Thoke Gift Box")
                .price(new BigDecimal("12000.00"))
                .initialStock(30)
                .build();

        CreateProductRequest product3 = CreateProductRequest.builder()
                .sku("COF-003")
                .name("Pyin Oo Lwin Arabica Coffee 250g")
                .price(new BigDecimal("15500.00"))
                .initialStock(25)
                .build();

        MvcResult p1Result = mockMvc.perform(post("/api/v1/pos/products")
                        .header("X-Tenant-Id", tenantId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(product1)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.sku").value("TEA-001"))
                .andExpect(jsonPath("$.data.price").value(8500.00))
                .andExpect(jsonPath("$.data.currency").value("MMK"))
                .andExpect(jsonPath("$.data.totalStock").value(50))
                .andExpect(jsonPath("$.data.reservedStock").value(0))
                .andExpect(jsonPath("$.data.availableStock").value(50))
                .andExpect(jsonPath("$.data.version").value(0))
                .andReturn();

        UUID product1Id = UUID.fromString(
                objectMapper.readTree(p1Result.getResponse().getContentAsString()).at("/data/id").asText()
        );

        mockMvc.perform(post("/api/v1/pos/products")
                        .header("X-Tenant-Id", tenantId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(product2)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.sku").value("SNK-002"))
                .andExpect(jsonPath("$.data.availableStock").value(30));

        mockMvc.perform(post("/api/v1/pos/products")
                        .header("X-Tenant-Id", tenantId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(product3)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.sku").value("COF-003"))
                .andExpect(jsonPath("$.data.availableStock").value(25));

        // 3. Update price and add stock safely with optimistic locking (version 0 -> 1)
        UpdateProductRequest updateReq = UpdateProductRequest.builder()
                .price(new BigDecimal("9000.00"))
                .stockDelta(15)
                .version(0L)
                .build();

        mockMvc.perform(patch("/api/v1/pos/products/{productId}", product1Id)
                        .header("X-Tenant-Id", tenantId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(updateReq)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.price").value(9000.00))
                .andExpect(jsonPath("$.data.totalStock").value(65))
                .andExpect(jsonPath("$.data.reservedStock").value(0))
                .andExpect(jsonPath("$.data.availableStock").value(65))
                .andExpect(jsonPath("$.data.version").value(1));

        // 4. Verify optimistic lock conflict when passing stale version (version = 0)
        mockMvc.perform(patch("/api/v1/pos/products/{productId}", product1Id)
                        .header("X-Tenant-Id", tenantId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(updateReq)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.success").value(false));

        // 5. Verify zero-oversell protection (reducing stock below 0 fails with 400 Bad Request)
        UpdateProductRequest invalidStockReduction = UpdateProductRequest.builder()
                .stockDelta(-100)
                .version(1L)
                .build();

        mockMvc.perform(patch("/api/v1/pos/products/{productId}", product1Id)
                        .header("X-Tenant-Id", tenantId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(invalidStockReduction)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success").value(false));

        // 6. List all products and verify all 3 products and stock fields
        MvcResult listResult = mockMvc.perform(get("/api/v1/pos/products")
                        .header("X-Tenant-Id", tenantId.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.length()").value(3))
                .andReturn();

        JsonNode productsArray = objectMapper.readTree(listResult.getResponse().getContentAsString()).get("data");
        assertThat(productsArray).hasSize(3);
        // Sorted by SKU: COF-003, SNK-002, TEA-001
        assertThat(productsArray.get(0).get("sku").asText()).isEqualTo("COF-003");
        assertThat(productsArray.get(0).get("total_stock").asInt()).isEqualTo(25);
        assertThat(productsArray.get(0).get("reserved_stock").asInt()).isEqualTo(0);
        assertThat(productsArray.get(0).get("available_stock").asInt()).isEqualTo(25);

        assertThat(productsArray.get(2).get("sku").asText()).isEqualTo("TEA-001");
        assertThat(productsArray.get(2).get("total_stock").asInt()).isEqualTo(65);
        assertThat(productsArray.get(2).get("reserved_stock").asInt()).isEqualTo(0);
        assertThat(productsArray.get(2).get("available_stock").asInt()).isEqualTo(65);

        // 7. Verify isolated Merchant POS authentication & /pos.html session guard
        mockMvc.perform(get("/pos.html"))
                .andExpect(status().is3xxRedirection());

        MvcResult merchantLoginPageResult = mockMvc.perform(get("/merchant-login.html"))
                .andExpect(status().isOk())
                .andReturn();
        String merchantLoginHtml = merchantLoginPageResult.getResponse().getContentAsString();
        assertThat(merchantLoginHtml).contains("#FAF9F5");
        assertThat(merchantLoginHtml).contains("#1C1C1E");
        assertThat(merchantLoginHtml).contains("Store Access Key");
        assertThat(merchantLoginHtml).contains("/api/v1/pos/merchants/");
        assertThat(merchantLoginHtml).doesNotContain("/admin.html");

        MvcResult merchantLoginResult = mockMvc.perform(post("/api/v1/auth/merchant/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(MerchantLoginRequest.builder()
                                .tenantUuid(tenantId)
                                .build())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.tenantId").value(tenantId.toString()))
                .andExpect(jsonPath("$.data.subscriptionStatus").value("ACTIVE"))
                .andReturn();

        String merchantSessionToken = objectMapper.readTree(merchantLoginResult.getResponse().getContentAsString())
                .at("/data/sessionToken").asText();

        MvcResult posHtmlResult = mockMvc.perform(get("/pos.html")
                        .header("X-Merchant-Session-Token", merchantSessionToken))
                .andExpect(status().isOk())
                .andReturn();
        String html = posHtmlResult.getResponse().getContentAsString();
        assertThat(html).contains("Multi-Tenant Seller POS Dashboard");
        assertThat(html).contains("#FAF9F5");
        assertThat(html).contains("#1C1C1E");
        assertThat(html).contains("#E5E4DE");
        assertThat(html).contains("/api/v1/auth/merchant/me");
        assertThat(html).contains("/api/v1/pos/products");
        assertThat(html).contains("/api/v1/pos/orders");
        assertThat(html).contains("playNewOrderChime");
        assertThat(html).contains("computeTtlMetrics");
        assertThat(html).contains("LOW_STOCK_THRESHOLD");
        assertThat(html).contains("Confirm Order");
        assertThat(html).contains("Cancel Order");
        assertThat(html).contains("Live Queue");
        assertThat(html).contains("Order History / Archive");
        assertThat(html).contains("switchOrderTab");
        assertThat(html).contains("historyStatusFilter");
        assertThat(html).contains("historyDateFilter");
        assertThat(html).contains("changeHistoryPage");
        assertThat(html).contains("orderDetailsModal");
        assertThat(html).contains("openOrderDetailsModal");
        assertThat(html).contains("detailCustomerName");
        assertThat(html).contains("detailCustomerPhone");
        assertThat(html).contains("detailCustomerAddress");
        assertThat(html).contains("detailItemsTableBody");
        assertThat(html).contains("detailTotalAmount");
        assertThat(html).contains("Product Type & Stock Architecture");
        assertThat(html).contains("Simple Product (Single Stock)");
        assertThat(html).contains("Product with Variants (Tree Stock)");
        assertThat(html).contains("variantTreeCardsContainer");
        assertThat(html).contains("leafStockModal");
        assertThat(html).contains("openLeafStockModal");
        assertThat(html).contains("saveLeafStockAdjustment");
        assertThat(html).contains("treeTotalStockBadge");
        assertThat(html).doesNotContain("/admin.html");

        // 8. Verify Super-Admin Merchant Suspend/Activate and Bot Token Rotation + suspended merchant login block
        mockMvc.perform(patch("/api/v1/pos/merchants/{merchantId}", tenantId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(UpdateMerchantRequest.builder()
                                .isActive(false)
                                .telegramBotToken("987654321:ROTATED-BOT-TOKEN-XYZ")
                                .subscriptionTier("ENTERPRISE")
                                .build())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.isActive").value(false))
                .andExpect(jsonPath("$.data.subscriptionStatus").value("SUSPENDED"))
                .andExpect(jsonPath("$.data.telegramBotToken").value("987654321:ROTATED-BOT-TOKEN-XYZ"))
                .andExpect(jsonPath("$.data.subscriptionTier").value("ENTERPRISE"));

        // Suspended merchant must be rejected when logging in or accessing /pos.html
        mockMvc.perform(post("/api/v1/auth/merchant/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(MerchantLoginRequest.builder()
                                .tenantUuid(tenantId)
                                .build())))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(get("/pos.html")
                        .header("X-Merchant-Session-Token", merchantSessionToken))
                .andExpect(status().is3xxRedirection());

        // 9. Verify secured /api/v1/admin/merchants endpoints and Super-Admin login session
        mockMvc.perform(get("/api/v1/admin/merchants"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.success").value(false));

        mockMvc.perform(get("/api/v1/admin/merchants")
                        .header("X-Admin-Master-Key", "wrong-key"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.success").value(false));

        String validAdminKey = "posbot-super-admin-master-key";

        MvcResult adminRegisterResult = mockMvc.perform(post("/api/v1/admin/merchants")
                        .header("X-Admin-Master-Key", validAdminKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(CreateMerchantRequest.builder()
                                .name("Mandalay Silk & Gems")
                                .currency("MMK")
                                .subscriptionTier("GROWTH")
                                .telegramBotToken("777888999:AAH_mandalay_secret_token_9999")
                                .build())))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.name").value("Mandalay Silk & Gems"))
                .andExpect(jsonPath("$.data.hasBotToken").value(true))
                .andExpect(jsonPath("$.data.maskedBotToken").value("77788••••••••••••9999"))
                .andExpect(jsonPath("$.data.subscriptionStatus").value("ACTIVE"))
                .andReturn();

        UUID adminCreatedTenantId = UUID.fromString(
                objectMapper.readTree(adminRegisterResult.getResponse().getContentAsString()).at("/data/id").asText()
        );

        MvcResult listMerchantsResult = mockMvc.perform(get("/api/v1/admin/merchants")
                        .header("X-Admin-Master-Key", validAdminKey))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andReturn();

        JsonNode listNode = objectMapper.readTree(listMerchantsResult.getResponse().getContentAsString()).at("/data");
        assertThat(listNode.isArray()).isTrue();
        boolean foundCreatedMerchantWithToken = false;
        for (JsonNode m : listNode) {
            if (adminCreatedTenantId.toString().equals(m.path("id").asText())) {
                assertThat(m.path("hasBotToken").asBoolean()).isTrue();
                assertThat(m.path("maskedBotToken").asText()).isNotEmpty();
                foundCreatedMerchantWithToken = true;
                break;
            }
        }
        assertThat(foundCreatedMerchantWithToken).isTrue();

        mockMvc.perform(patch("/api/v1/admin/merchants/{tenantId}/status", adminCreatedTenantId)
                        .header("X-Admin-Master-Key", validAdminKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(UpdateMerchantStatusRequest.builder()
                                .isActive(false)
                                .build())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.isActive").value(false))
                .andExpect(jsonPath("$.data.subscriptionStatus").value("SUSPENDED"));

        mockMvc.perform(patch("/api/v1/admin/merchants/{tenantId}/token", adminCreatedTenantId)
                        .header("X-Admin-Master-Key", validAdminKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(UpdateMerchantTokenRequest.builder()
                                .telegramBotToken("999111222:AAH_new_rotated_secret_5678")
                                .build())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.telegramBotToken").value("999111222:AAH_new_rotated_secret_5678"))
                .andExpect(jsonPath("$.data.maskedBotToken").value("99911••••••••••••5678"));

        // Verify unauthenticated /admin.html redirects to /admin-login.html
        mockMvc.perform(get("/admin.html"))
                .andExpect(status().is3xxRedirection());

        MvcResult adminLoginPageResult = mockMvc.perform(get("/admin-login.html"))
                .andExpect(status().isOk())
                .andReturn();
        String adminLoginHtml = adminLoginPageResult.getResponse().getContentAsString();
        assertThat(adminLoginHtml).contains("#FAF9F5");
        assertThat(adminLoginHtml).contains("#1C1C1E");
        assertThat(adminLoginHtml).contains("validateMasterKeyInput");
        assertThat(adminLoginHtml).doesNotContain("/pos.html");

        MvcResult adminLoginResult = mockMvc.perform(post("/api/v1/auth/admin/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(AdminLoginRequest.builder()
                                .adminKey(validAdminKey)
                                .build())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.role").value("SUPER_ADMIN"))
                .andReturn();

        String adminSessionToken = objectMapper.readTree(adminLoginResult.getResponse().getContentAsString())
                .at("/data/sessionToken").asText();

        MvcResult adminHtmlResult = mockMvc.perform(get("/admin.html")
                        .header("X-Admin-Session-Token", adminSessionToken))
                .andExpect(status().isOk())
                .andReturn();
        String adminHtml = adminHtmlResult.getResponse().getContentAsString();
        assertThat(adminHtml).contains("Super-Admin Console");
        assertThat(adminHtml).contains("#FAF9F5");
        assertThat(adminHtml).contains("#1C1C1E");
        assertThat(adminHtml).contains("Register New Merchant");
        assertThat(adminHtml).contains("Rotate Bot Token");
        assertThat(adminHtml).contains("System Audit Logs");
        assertThat(adminHtml).contains("/api/v1/admin/merchants");
        assertThat(adminHtml).doesNotContain("/pos.html");
    }
}


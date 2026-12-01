package com.brlrlr.posbot.bot;

import com.brlrlr.posbot.bot.controller.TelegramWebhookController;
import com.brlrlr.posbot.bot.dto.OrderPlacementToolResult;
import com.brlrlr.posbot.bot.dto.OrderStatusToolResult;
import com.brlrlr.posbot.bot.dto.PendingCheckoutState;
import com.brlrlr.posbot.bot.dto.ProductStockToolResult;
import com.brlrlr.posbot.bot.dto.SkuQtyPair;
import com.brlrlr.posbot.bot.dto.TelegramUpdateRequest;
import com.brlrlr.posbot.bot.service.BotToolService;
import com.brlrlr.posbot.bot.service.ChatSessionService;
import com.brlrlr.posbot.bot.service.GeminiAgentService;
import com.brlrlr.posbot.bot.service.TelegramBotClient;
import com.brlrlr.posbot.common.exception.UnauthorizedException;
import com.brlrlr.posbot.order.entity.OrderStatus;
import com.brlrlr.posbot.pos.dto.CreateMerchantRequest;
import com.brlrlr.posbot.pos.dto.CreateProductRequest;
import com.brlrlr.posbot.pos.model.ProductVariant;
import com.brlrlr.posbot.pos.service.MerchantService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.web.client.RestClient;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.test.web.client.match.MockRestRequestMatchers;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withBadRequest;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class TelegramBotWebhookIntegrationTest {

        @Autowired
        private MockMvc mockMvc;

        @Autowired
        private ObjectMapper objectMapper;

        @Autowired
        private BotToolService botToolService;

        @Autowired
        private GeminiAgentService geminiAgentService;

        @Autowired
        private ChatSessionService chatSessionService;

        @Autowired
        private MerchantService merchantService;

        @Value("${app.telegram.webhook-secret-token:}")
        private String webhookSecretToken;

        @Test
        @DisplayName("Phase 1C: BotToolService functions and Telegram Webhook Function-Calling Loop (Burmese & English)")
        void shouldExecuteBotToolsAndHandleTelegramWebhookConversation() throws Exception {
                // 1. Create Merchant & 2 Products via POS API
                MvcResult merchantRes = mockMvc.perform(post("/api/v1/pos/merchants")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(CreateMerchantRequest.builder()
                                                .name("Shwe Rangoon Mart")
                                                .telegramBotToken("999888:TEST-BOT-TOKEN")
                                                .currency("MMK")
                                                .build())))
                                .andExpect(status().isCreated())
                                .andReturn();

                UUID tenantId = UUID.fromString(
                                objectMapper.readTree(merchantRes.getResponse().getContentAsString()).at("/data/id")
                                                .asText());

                MvcResult p1Res = mockMvc.perform(post("/api/v1/pos/products")
                                .header("X-Tenant-Id", tenantId.toString())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(CreateProductRequest.builder()
                                                .sku("TEA-101")
                                                .name("Royal Myanmar Teamix")
                                                .price(new BigDecimal("8500.00"))
                                                .initialStock(30)
                                                .build())))
                                .andExpect(status().isCreated())
                                .andReturn();
                UUID product1Id = UUID.fromString(
                                objectMapper.readTree(p1Res.getResponse().getContentAsString()).at("/data/id")
                                                .asText());

                MvcResult p2Res = mockMvc.perform(post("/api/v1/pos/products")
                                .header("X-Tenant-Id", tenantId.toString())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(CreateProductRequest.builder()
                                                .sku("COFFEE-ARABICA-500G")
                                                .name("Arabica Coffee Beans 500g")
                                                .price(new BigDecimal("25000.00"))
                                                .initialStock(15)
                                                .build())))
                                .andExpect(status().isCreated())
                                .andReturn();
                UUID product2Id = UUID.fromString(
                                objectMapper.readTree(p2Res.getResponse().getContentAsString()).at("/data/id")
                                                .asText());

                // 2. Verify BotToolService directly
                List<ProductStockToolResult> stockResults = botToolService.searchProductStock(tenantId, "TEA");
                assertThat(stockResults).hasSize(1);
                assertThat(stockResults.get(0).getSku()).isEqualTo("TEA-101");
                assertThat(stockResults.get(0).getAvailableStock()).isEqualTo(30);
                assertThat(stockResults.get(0).getPrice()).isEqualByComparingTo("8500.00");

                // Generic browsing keywords ("what products do you have", "menu", "all") return
                // all active in-stock products
                List<ProductStockToolResult> genericBrowseResults = botToolService.searchProductStock(tenantId,
                                "what products do you have in stock");
                assertThat(genericBrowseResults).hasSize(2);

                // Non-matching specific keyword falls back to returning all active in-stock
                // products
                List<ProductStockToolResult> fallbackResults = botToolService.searchProductStock(tenantId,
                                "NONEXISTENT-XYZ");
                assertThat(fallbackResults).hasSize(2);

                OrderPlacementToolResult directOrder = botToolService.placeCustomerOrder(
                                tenantId,
                                "777001",
                                "Ma Hnin",
                                List.of(SkuQtyPair.builder().sku("TEA-101").quantity(2).build()));
                assertThat(directOrder.getOrderNumber()).startsWith("ORD-");
                assertThat(directOrder.getStatus()).isEqualTo(OrderStatus.PENDING);
                assertThat(directOrder.getTotalAmount()).isEqualByComparingTo("17000.00");
                assertThat(directOrder.getExpiresAt()).isNotNull();

                OrderStatusToolResult directStatus = botToolService.checkOrderStatus(tenantId,
                                directOrder.getOrderNumber());
                assertThat(directStatus.getStatus()).isEqualTo(OrderStatus.PENDING);

                // Available stock for TEA-101 should now be 28 (30 - 2)
                // 3. Test TelegramWebhookController: Buyer asks in Burmese about TEA-101 stock
                TelegramUpdateRequest burmeseStockInquiry = TelegramUpdateRequest.builder()
                                .updateId(1001L)
                                .message(TelegramUpdateRequest.TelegramMessage.builder()
                                                .messageId(1L)
                                                .chat(TelegramUpdateRequest.TelegramChat.builder().id(888999L)
                                                                .type("private").build())
                                                .from(TelegramUpdateRequest.TelegramUser.builder().id(888999L)
                                                                .firstName("Ko").lastName("Min").build())
                                                .text("TEA-101 လက်ကျန် ဈေး ရှိလား")
                                                .build())
                                .build();

                mockMvc.perform(post("/api/v1/webhooks/telegram/{tenantId}", tenantId)
                                .header("X-Telegram-Bot-Api-Secret-Token", webhookSecretToken)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(burmeseStockInquiry)))
                                .andExpect(status().isOk())
                                .andExpect(jsonPath("$.success").value(true))
                                .andExpect(jsonPath("$.data.executedTools[0]").value("searchProductStock"))
                                .andExpect(jsonPath("$.data.replyText")
                                                .value(org.hamcrest.Matchers.containsString("TEA-101")))
                                .andExpect(jsonPath("$.data.replyText")
                                                .value(org.hamcrest.Matchers.containsString("8500.00")))
                                .andExpect(jsonPath("$.data.replyText")
                                                .value(org.hamcrest.Matchers.containsString("28")));

                // 4. Test TelegramWebhookController: Buyer places an order in Burmese ("TEA-101
                // 3 ခု မှာမယ်")
                assertThat(chatSessionService.getConversationState(tenantId, "888999"))
                                .isEqualTo(PendingCheckoutState.CheckoutStep.IDLE);

                // Step 4a: Order initiation -> switches to AWAITING_NAME and prompts for Name
                // (stock is NOT locked yet)
                TelegramUpdateRequest burmeseOrderMsg = TelegramUpdateRequest.builder()
                                .updateId(1002L)
                                .message(TelegramUpdateRequest.TelegramMessage.builder()
                                                .messageId(2L)
                                                .chat(TelegramUpdateRequest.TelegramChat.builder().id(888999L)
                                                                .type("private").build())
                                                .from(TelegramUpdateRequest.TelegramUser.builder().id(888999L)
                                                                .firstName("Ko").lastName("Min").build())
                                                .text("TEA-101 3 ခု မှာမယ်")
                                                .build())
                                .build();

                mockMvc.perform(post("/api/v1/webhooks/telegram/{tenantId}", tenantId)
                                .header("X-Telegram-Bot-Api-Secret-Token", webhookSecretToken)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(burmeseOrderMsg)))
                                .andExpect(status().isOk())
                                .andExpect(jsonPath("$.data.replyText")
                                                .value(org.hamcrest.Matchers.containsString("Name")));

                assertThat(chatSessionService.getConversationState(tenantId, "888999"))
                                .isEqualTo(PendingCheckoutState.CheckoutStep.AWAITING_NAME);

                // Verify TEA-101 stock is still 28 available (not locked before checkout
                // details complete)
                mockMvc.perform(get("/api/v1/pos/products/{id}", product1Id)
                                .header("X-Tenant-Id", tenantId.toString()))
                                .andExpect(status().isOk())
                                .andExpect(jsonPath("$.data.reservedStock").value(2))
                                .andExpect(jsonPath("$.data.availableStock").value(28));

                // Step 4b: Buyer replies with Name -> switches to AWAITING_PHONE and prompts
                // for Phone Number
                TelegramUpdateRequest burmeseNameMsg = TelegramUpdateRequest.builder()
                                .chatId("888999")
                                .customerName("Ko Min")
                                .text("Ko Min")
                                .build();

                mockMvc.perform(post("/api/v1/webhooks/telegram/{tenantId}", tenantId)
                                .header("X-Telegram-Bot-Api-Secret-Token", webhookSecretToken)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(burmeseNameMsg)))
                                .andExpect(status().isOk())
                                .andExpect(jsonPath("$.data.replyText")
                                                .value(org.hamcrest.Matchers.containsString("Phone Number")));

                assertThat(chatSessionService.getConversationState(tenantId, "888999"))
                                .isEqualTo(PendingCheckoutState.CheckoutStep.AWAITING_PHONE);

                // Step 4c: Buyer replies with Phone Number -> switches to AWAITING_ADDRESS and
                // prompts for Delivery Address
                TelegramUpdateRequest burmesePhoneMsg = TelegramUpdateRequest.builder()
                                .chatId("888999")
                                .customerName("Ko Min")
                                .text("09123456789")
                                .build();

                mockMvc.perform(post("/api/v1/webhooks/telegram/{tenantId}", tenantId)
                                .header("X-Telegram-Bot-Api-Secret-Token", webhookSecretToken)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(burmesePhoneMsg)))
                                .andExpect(status().isOk())
                                .andExpect(jsonPath("$.data.replyText")
                                                .value(org.hamcrest.Matchers.containsString("Delivery Address")));

                assertThat(chatSessionService.getConversationState(tenantId, "888999"))
                                .isEqualTo(PendingCheckoutState.CheckoutStep.AWAITING_ADDRESS);

                // Step 4d: Buyer replies with Delivery Address -> calls
                // OrderReservationService.createReservationOrder, resets to IDLE, and replies
                // with summary & 15-min hold notice
                TelegramUpdateRequest burmeseAddressMsg = TelegramUpdateRequest.builder()
                                .chatId("888999")
                                .customerName("Ko Min")
                                .text("No. 42, Pyay Road, Kamayut, Yangon")
                                .build();

                MvcResult webhookOrderRes = mockMvc.perform(post("/api/v1/webhooks/telegram/{tenantId}", tenantId)
                                .header("X-Telegram-Bot-Api-Secret-Token", webhookSecretToken)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(burmeseAddressMsg)))
                                .andExpect(status().isOk())
                                .andExpect(jsonPath("$.data.executedTools[0]").value("placeCustomerOrder"))
                                .andExpect(jsonPath("$.data.replyText")
                                                .value(org.hamcrest.Matchers
                                                                .containsString("TEA-101 x 3 = 25500.00 MMK")))
                                .andExpect(jsonPath("$.data.replyText")
                                                .value(org.hamcrest.Matchers.containsString("15-min hold")))
                                .andExpect(jsonPath("$.data.replyText")
                                                .value(org.hamcrest.Matchers.containsString("25500.00")))
                                .andExpect(jsonPath("$.data.replyText")
                                                .value(org.hamcrest.Matchers.containsString("09123456789")))
                                .andExpect(jsonPath("$.data.replyText")
                                                .value(org.hamcrest.Matchers
                                                                .containsString("No. 42, Pyay Road, Kamayut, Yangon")))
                                .andExpect(jsonPath("$.data.replyText").value(
                                                org.hamcrest.Matchers.containsString("PENDING")))
                                .andReturn();

                assertThat(chatSessionService.getConversationState(tenantId, "888999"))
                                .isEqualTo(PendingCheckoutState.CheckoutStep.IDLE);

                String replyText = objectMapper.readTree(webhookOrderRes.getResponse().getContentAsString())
                                .at("/data/replyText").asText();
                Matcher m = Pattern.compile("(ORD-\\d{8}-\\d{6})").matcher(replyText);
                assertThat(m.find()).isTrue();
                String webhookOrderNumber = m.group(1);

                // Verify TEA-101 stock in DB: total=30, reserved=5 (2 + 3), available=25
                mockMvc.perform(get("/api/v1/pos/products/{id}", product1Id)
                                .header("X-Tenant-Id", tenantId.toString()))
                                .andExpect(status().isOk())
                                .andExpect(jsonPath("$.data.totalStock").value(30))
                                .andExpect(jsonPath("$.data.reservedStock").value(5))
                                .andExpect(jsonPath("$.data.availableStock").value(25));

                // 5. Buyer checks order status in English via Telegram Webhook
                TelegramUpdateRequest statusCheckMsg = TelegramUpdateRequest.builder()
                                .chatId("888999")
                                .customerName("Ko Min")
                                .text("Please check order status for " + webhookOrderNumber)
                                .build();

                mockMvc.perform(post("/api/v1/webhooks/telegram/{tenantId}", tenantId)
                                .header("X-Telegram-Bot-Api-Secret-Token", webhookSecretToken)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(statusCheckMsg)))
                                .andExpect(status().isOk())
                                .andExpect(jsonPath("$.data.executedTools[0]").value("checkOrderStatus"))
                                .andExpect(jsonPath("$.data.replyText")
                                                .value(org.hamcrest.Matchers.containsString(webhookOrderNumber)))
                                .andExpect(jsonPath("$.data.replyText").value(
                                                org.hamcrest.Matchers.containsString("PENDING")));

                // 6. Buyer orders by Product Name containing "500g" ("Arabica Coffee Beans 500g
                // 3 ခုမှာမယ်")
                TelegramUpdateRequest productNameOrderMsg = TelegramUpdateRequest.builder()
                                .updateId(1003L)
                                .message(TelegramUpdateRequest.TelegramMessage.builder()
                                                .messageId(3L)
                                                .chat(TelegramUpdateRequest.TelegramChat.builder().id(999000111L)
                                                                .type("private").build())
                                                .from(TelegramUpdateRequest.TelegramUser.builder().id(999000111L)
                                                                .firstName("Ko").lastName("Thura").build())
                                                .text("Arabica Coffee Beans 500g 3 ခုမှာမယ်")
                                                .build())
                                .build();

                mockMvc.perform(post("/api/v1/webhooks/telegram/{tenantId}", tenantId)
                                .header("X-Telegram-Bot-Api-Secret-Token", webhookSecretToken)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(productNameOrderMsg)))
                                .andExpect(status().isOk())
                                .andExpect(jsonPath("$.data.replyText")
                                                .value(org.hamcrest.Matchers.containsString("Name")));

                mockMvc.perform(post("/api/v1/webhooks/telegram/{tenantId}", tenantId)
                                .header("X-Telegram-Bot-Api-Secret-Token", webhookSecretToken)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(TelegramUpdateRequest.builder()
                                                .chatId("999000111")
                                                .text("Ko Thura")
                                                .build())))
                                .andExpect(status().isOk())
                                .andExpect(jsonPath("$.data.replyText")
                                                .value(org.hamcrest.Matchers.containsString("Phone Number")));

                mockMvc.perform(post("/api/v1/webhooks/telegram/{tenantId}", tenantId)
                                .header("X-Telegram-Bot-Api-Secret-Token", webhookSecretToken)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(TelegramUpdateRequest.builder()
                                                .chatId("999000111")
                                                .text("09987654321")
                                                .build())))
                                .andExpect(status().isOk())
                                .andExpect(jsonPath("$.data.replyText")
                                                .value(org.hamcrest.Matchers.containsString("Delivery Address")));

                mockMvc.perform(post("/api/v1/webhooks/telegram/{tenantId}", tenantId)
                                .header("X-Telegram-Bot-Api-Secret-Token", webhookSecretToken)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(TelegramUpdateRequest.builder()
                                                .chatId("999000111")
                                                .text("Bahan Township, Yangon")
                                                .build())))
                                .andExpect(status().isOk())
                                .andExpect(jsonPath("$.data.executedTools").value(
                                                org.hamcrest.Matchers.hasItem("placeCustomerOrder")))
                                .andExpect(jsonPath("$.data.replyText")
                                                .value(org.hamcrest.Matchers.containsString("75000.00")))
                                .andExpect(jsonPath("$.data.replyText").value(
                                                org.hamcrest.Matchers.containsString("PENDING")));

                // Verify COFFEE-ARABICA-500G stock in DB: total=15, reserved=3, available=12
                mockMvc.perform(get("/api/v1/pos/products/{id}", product2Id)
                                .header("X-Tenant-Id", tenantId.toString()))
                                .andExpect(status().isOk())
                                .andExpect(jsonPath("$.data.totalStock").value(15))
                                .andExpect(jsonPath("$.data.reservedStock").value(3))
                                .andExpect(jsonPath("$.data.availableStock").value(12));
        }

        @Test
        @DisplayName("Phase 1C: Validate X-Telegram-Bot-Api-Secret-Token, default plain-text sendMessage, and BadRequest retry without parse_mode")
        void shouldValidateSecretTokenAndSendTelegramMarkdownReply() {
                RestClient.Builder builder = RestClient.builder().baseUrl("https://api.telegram.org");
                MockRestServiceServer mockServer = MockRestServiceServer.bindTo(builder).build();
                TelegramBotClient liveBotClient = new TelegramBotClient(builder.build(), true);

                // 1. Default sendMessageIfEnabled omits parse_mode so underscores never fail
                mockServer.expect(requestTo("https://api.telegram.org/bot123456:SECRET-BOT-TOKEN/sendMessage"))
                                .andExpect(method(HttpMethod.POST))
                                .andExpect(content().contentType(MediaType.APPLICATION_JSON))
                                .andExpect(MockRestRequestMatchers.jsonPath("$.chat_id").value("888999"))
                                .andExpect(MockRestRequestMatchers.jsonPath("$.parse_mode").doesNotExist())
                                .andExpect(MockRestRequestMatchers.jsonPath("$.text")
                                                .value(org.hamcrest.Matchers.containsString("available_stock: 15")))
                                .andRespond(withSuccess("{\"ok\":true}", MediaType.APPLICATION_JSON));

                // 2. If parse_mode="Markdown" is explicitly passed and Telegram returns 400 Bad
                // Request, it immediately retries without parse_mode
                mockServer.expect(requestTo("https://api.telegram.org/bot123456:SECRET-BOT-TOKEN/sendMessage"))
                                .andExpect(method(HttpMethod.POST))
                                .andExpect(MockRestRequestMatchers.jsonPath("$.parse_mode").value("Markdown"))
                                .andRespond(withBadRequest().body(
                                                "{\"ok\":false,\"error_code\":400,\"description\":\"Bad Request: can't parse entities\"}")
                                                .contentType(MediaType.APPLICATION_JSON));

                mockServer.expect(requestTo("https://api.telegram.org/bot123456:SECRET-BOT-TOKEN/sendMessage"))
                                .andExpect(method(HttpMethod.POST))
                                .andExpect(MockRestRequestMatchers.jsonPath("$.chat_id").value("888999"))
                                .andExpect(MockRestRequestMatchers.jsonPath("$.parse_mode").doesNotExist())
                                .andExpect(MockRestRequestMatchers.jsonPath("$.text")
                                                .value(org.hamcrest.Matchers.containsString("Order Confirmed")))
                                .andRespond(withSuccess("{\"ok\":true}", MediaType.APPLICATION_JSON));

                liveBotClient.sendMessageIfEnabled("123456:SECRET-BOT-TOKEN", "888999",
                                "COFFEE-ARABICA-500G | available_stock: 15");
                liveBotClient.sendMessageIfEnabled("123456:SECRET-BOT-TOKEN", "888999", "✅ *Order Confirmed!* SKU_1",
                                "Markdown");
                mockServer.verify();

                TelegramWebhookController securedController = new TelegramWebhookController(
                                geminiAgentService,
                                merchantService,
                                liveBotClient,
                                "my-webhook-secret-123");

                TelegramUpdateRequest update = TelegramUpdateRequest.builder()
                                .text("hello")
                                .chatId("888999")
                                .build();

                assertThatThrownBy(() -> securedController.receiveTelegramUpdate(
                                UUID.randomUUID(),
                                "wrong-secret",
                                update)).isInstanceOf(UnauthorizedException.class);
        }

        @Test
        @DisplayName("Hierarchical Variant Drill-Down (Level 1 -> Level 2) and Multi-Variant One-Sentence Ordering")
        void shouldDrillDownHierarchicalVariantsAndStageMultiVariantItems() throws Exception {
                // 1. Setup Merchant & Product with Hierarchical Leaf Variants (Color & Size)
                MvcResult merchantRes = mockMvc.perform(post("/api/v1/pos/merchants")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(CreateMerchantRequest.builder()
                                                .name("Yangon Boutique")
                                                .currency("MMK")
                                                .build())))
                                .andExpect(status().isCreated())
                                .andReturn();

                UUID tenantId = UUID.fromString(
                                objectMapper.readTree(merchantRes.getResponse().getContentAsString()).at("/data/id")
                                                .asText());

                Map<String, String> attrs1 = new LinkedHashMap<>();
                attrs1.put("Color", "Black");
                attrs1.put("Size", "S");
                ProductVariant leaf1 = ProductVariant.builder()
                                .variantSku("SHIRT-BLACK-S")
                                .attributes(attrs1)
                                .totalStock(5)
                                .reservedStock(0)
                                .build();

                Map<String, String> attrs2 = new LinkedHashMap<>();
                attrs2.put("Color", "Black");
                attrs2.put("Size", "M");
                ProductVariant leaf2 = ProductVariant.builder()
                                .variantSku("SHIRT-BLACK-M")
                                .attributes(attrs2)
                                .totalStock(10)
                                .reservedStock(0)
                                .build();

                Map<String, String> attrs3 = new LinkedHashMap<>();
                attrs3.put("Color", "White");
                attrs3.put("Size", "L");
                ProductVariant leaf3 = ProductVariant.builder()
                                .variantSku("SHIRT-WHITE-L")
                                .attributes(attrs3)
                                .totalStock(8)
                                .reservedStock(0)
                                .build();

                CreateProductRequest createProdReq = CreateProductRequest.builder()
                                .sku("SHIRT-001")
                                .name("Shirt")
                                .price(new BigDecimal("20000.00"))
                                .variants(List.of(leaf1, leaf2, leaf3))
                                .build();

                MvcResult prodRes = mockMvc.perform(post("/api/v1/pos/products")
                                .header("X-Tenant-Id", tenantId.toString())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(createProdReq)))
                                .andExpect(status().isCreated())
                                .andReturn();

                UUID productId = UUID.fromString(
                                objectMapper.readTree(prodRes.getResponse().getContentAsString()).at("/data/id")
                                                .asText());

                // Part A: Step-by-Step Drill-Down (Case A -> Case B -> Checkout)
                // Turn 1 (Case A): Buyer asks for Shirt without specifying variant ("Shirt မှာမယ်")
                TelegramUpdateRequest caseAMsg = TelegramUpdateRequest.builder()
                                .chatId("111222")
                                .customerName("Ko Aung")
                                .text("Shirt မှာမယ်")
                                .build();

                mockMvc.perform(post("/api/v1/webhooks/telegram/{tenantId}", tenantId)
                                .header("X-Telegram-Bot-Api-Secret-Token", webhookSecretToken)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(caseAMsg)))
                                .andExpect(status().isOk())
                                .andExpect(jsonPath("$.data.replyText")
                                                .value(org.hamcrest.Matchers.containsString("Shirt အတွက် ရရှိနိုင်သော Color များမှာ Black, White ဖြစ်ပါတယ်ရှင်။ ဘယ်အရောင်လေး ရွေးမလဲရှင်?")));

                // Turn 2 (Case B): Buyer chooses Level 1 ("Black")
                TelegramUpdateRequest caseBMsg = TelegramUpdateRequest.builder()
                                .chatId("111222")
                                .customerName("Ko Aung")
                                .text("Black")
                                .build();

                mockMvc.perform(post("/api/v1/webhooks/telegram/{tenantId}", tenantId)
                                .header("X-Telegram-Bot-Api-Secret-Token", webhookSecretToken)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(caseBMsg)))
                                .andExpect(status().isOk())
                                .andExpect(jsonPath("$.data.replyText")
                                                .value(org.hamcrest.Matchers.containsString("Black အရောင်မှာရရှိနိုင်သော Size များမှာ S (5 ခု), M (10 ခု) ရှိပါတယ်ရှင်။ ဘယ် Size နဲ့ အရေအတွက် ဘယ်လောက်ယူမလဲရှင်?")));

                // Turn 3: Buyer specifies Level 2 and quantity ("M 2 ခု")
                TelegramUpdateRequest l2Msg = TelegramUpdateRequest.builder()
                                .chatId("111222")
                                .customerName("Ko Aung")
                                .text("M 2 ခု")
                                .build();

                mockMvc.perform(post("/api/v1/webhooks/telegram/{tenantId}", tenantId)
                                .header("X-Telegram-Bot-Api-Secret-Token", webhookSecretToken)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(l2Msg)))
                                .andExpect(status().isOk())
                                .andExpect(jsonPath("$.data.replyText")
                                                .value(org.hamcrest.Matchers.containsString("Full Name")));

                // Complete checkout details
                mockMvc.perform(post("/api/v1/webhooks/telegram/{tenantId}", tenantId)
                                .header("X-Telegram-Bot-Api-Secret-Token", webhookSecretToken)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(TelegramUpdateRequest.builder()
                                                .chatId("111222")
                                                .text("Ko Aung")
                                                .build())))
                                .andExpect(status().isOk())
                                .andExpect(jsonPath("$.data.replyText").value(org.hamcrest.Matchers.containsString("Phone Number")));

                mockMvc.perform(post("/api/v1/webhooks/telegram/{tenantId}", tenantId)
                                .header("X-Telegram-Bot-Api-Secret-Token", webhookSecretToken)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(TelegramUpdateRequest.builder()
                                                .chatId("111222")
                                                .text("0911223344")
                                                .build())))
                                .andExpect(status().isOk())
                                .andExpect(jsonPath("$.data.replyText").value(org.hamcrest.Matchers.containsString("Delivery Address")));

                mockMvc.perform(post("/api/v1/webhooks/telegram/{tenantId}", tenantId)
                                .header("X-Telegram-Bot-Api-Secret-Token", webhookSecretToken)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(TelegramUpdateRequest.builder()
                                                .chatId("111222")
                                                .text("Hledan, Kamayut, Yangon")
                                                .build())))
                                .andExpect(status().isOk())
                                .andExpect(jsonPath("$.data.executedTools[0]").value("placeCustomerOrder"))
                                .andExpect(jsonPath("$.data.replyText").value(org.hamcrest.Matchers.containsString("SHIRT-BLACK-M x 2 = 40000.00 MMK")))
                                .andExpect(jsonPath("$.data.replyText").value(org.hamcrest.Matchers.containsString("15-min hold")));

                // Verify DB stock for SHIRT-001: leaf2 (BLACK-M) total=10, reserved=2, avail=8
                mockMvc.perform(get("/api/v1/pos/products/{id}", productId)
                                .header("X-Tenant-Id", tenantId.toString()))
                                .andExpect(status().isOk())
                                .andExpect(jsonPath("$.data.variants[1].reservedStock").value(2))
                                .andExpect(jsonPath("$.data.variants[1].available_stock").value(8));

                // Part B: Multi-Variant Ordering in One Message (Case C)
                // "Shirt Black M 1 ထည် နဲ့ White L 2 ထည် မှာမယ်"
                TelegramUpdateRequest caseCMsg = TelegramUpdateRequest.builder()
                                .chatId("333444")
                                .customerName("Ma Su")
                                .text("Shirt Black M 1 ထည် နဲ့ White L 2 ထည် မှာမယ်")
                                .build();

                mockMvc.perform(post("/api/v1/webhooks/telegram/{tenantId}", tenantId)
                                .header("X-Telegram-Bot-Api-Secret-Token", webhookSecretToken)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(caseCMsg)))
                                .andExpect(status().isOk())
                                .andExpect(jsonPath("$.data.replyText")
                                                .value(org.hamcrest.Matchers.containsString("Full Name")));

                // Provide Name, Phone, and Address
                mockMvc.perform(post("/api/v1/webhooks/telegram/{tenantId}", tenantId)
                                .header("X-Telegram-Bot-Api-Secret-Token", webhookSecretToken)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(TelegramUpdateRequest.builder()
                                                .chatId("333444")
                                                .text("Ma Su")
                                                .build())))
                                .andExpect(status().isOk())
                                .andExpect(jsonPath("$.data.replyText").value(org.hamcrest.Matchers.containsString("Phone Number")));

                mockMvc.perform(post("/api/v1/webhooks/telegram/{tenantId}", tenantId)
                                .header("X-Telegram-Bot-Api-Secret-Token", webhookSecretToken)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(TelegramUpdateRequest.builder()
                                                .chatId("333444")
                                                .text("0955667788")
                                                .build())))
                                .andExpect(status().isOk())
                                .andExpect(jsonPath("$.data.replyText").value(org.hamcrest.Matchers.containsString("Delivery Address")));

                mockMvc.perform(post("/api/v1/webhooks/telegram/{tenantId}", tenantId)
                                .header("X-Telegram-Bot-Api-Secret-Token", webhookSecretToken)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(TelegramUpdateRequest.builder()
                                                .chatId("333444")
                                                .text("Sanchaung, Yangon")
                                                .build())))
                                .andExpect(status().isOk())
                                .andExpect(jsonPath("$.data.executedTools[0]").value("placeCustomerOrder"))
                                .andExpect(jsonPath("$.data.replyText").value(org.hamcrest.Matchers.containsString("SHIRT-BLACK-M x 1 = 20000.00 MMK")))
                                .andExpect(jsonPath("$.data.replyText").value(org.hamcrest.Matchers.containsString("SHIRT-WHITE-L x 2 = 40000.00 MMK")))
                                .andExpect(jsonPath("$.data.replyText").value(org.hamcrest.Matchers.containsString("60000.00 MMK")));

                // Verify DB stock after Case C order:
                // leaf1 (BLACK-S): reserved=0, avail=5
                // leaf2 (BLACK-M): reserved=3 (2+1), avail=7
                // leaf3 (WHITE-L): reserved=2, avail=6
                // Parent SHIRT-001: total=23, reserved=5, available=18
                mockMvc.perform(get("/api/v1/pos/products/{id}", productId)
                                .header("X-Tenant-Id", tenantId.toString()))
                                .andExpect(status().isOk())
                                .andExpect(jsonPath("$.data.totalStock").value(23))
                                .andExpect(jsonPath("$.data.reservedStock").value(5))
                                .andExpect(jsonPath("$.data.availableStock").value(18))
                                .andExpect(jsonPath("$.data.variants[1].reservedStock").value(3))
                                .andExpect(jsonPath("$.data.variants[1].available_stock").value(7))
                                .andExpect(jsonPath("$.data.variants[2].reservedStock").value(2))
                                .andExpect(jsonPath("$.data.variants[2].available_stock").value(6));
        }
}

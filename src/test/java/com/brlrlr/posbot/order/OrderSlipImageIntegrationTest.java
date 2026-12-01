package com.brlrlr.posbot.order;

import com.brlrlr.posbot.bot.service.TelegramBotClient;
import com.brlrlr.posbot.order.dto.CreateReservationOrderRequest;
import com.brlrlr.posbot.order.dto.OrderItemRequest;
import com.brlrlr.posbot.order.entity.Order;
import com.brlrlr.posbot.order.repository.OrderRepository;
import com.brlrlr.posbot.pos.dto.CreateMerchantRequest;
import com.brlrlr.posbot.pos.dto.CreateProductRequest;
import com.fasterxml.jackson.databind.JsonNode;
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

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class OrderSlipImageIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private OrderRepository orderRepository;

    @Value("${app.storage.base-dir}")
    private String storageBaseDir;

    @Test
    @DisplayName("Order Slip PNG: variants, Burmese customer data, on-the-fly generation, refresh on confirm, sendPhoto multipart")
    void shouldGenerateStreamAndSendOrderSlipPng() throws Exception {
        // 1. Merchant + product with variant attributes (JSONB)
        MvcResult merchantRes = mockMvc.perform(post("/api/v1/pos/merchants")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(CreateMerchantRequest.builder()
                                .name("Shwe Pwint Fashion & Retail")
                                .currency("MMK")
                                .build())))
                .andExpect(status().isCreated())
                .andReturn();
        UUID tenantId = UUID.fromString(objectMapper.readTree(merchantRes.getResponse().getContentAsString())
                .at("/data/id").asText());

        MvcResult productRes = mockMvc.perform(post("/api/v1/pos/products")
                        .header("X-Tenant-Id", tenantId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(CreateProductRequest.builder()
                                .sku("SHIRT-BLK-L")
                                .name("Cotton Polo Shirt")
                                .category("Apparel")
                                .variantAttributes(Map.of("Color", "Black", "Size", "L"))
                                .price(new BigDecimal("18500.00"))
                                .initialStock(12)
                                .build())))
                .andExpect(status().isCreated())
                .andReturn();
        JsonNode productNode = objectMapper.readTree(productRes.getResponse().getContentAsString()).get("data");
        assertThat(productNode.at("/variantAttributes/Color").asText()).isEqualTo("Black");
        assertThat(productNode.at("/category").asText()).isEqualTo("Apparel");

        // 2. Reserve an order with Burmese customer details
        MvcResult orderRes = mockMvc.perform(post("/api/v1/pos/orders")
                        .header("X-Tenant-Id", tenantId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(CreateReservationOrderRequest.builder()
                                .customerChatId("555000111")
                                .customerName("ကိုမင်းထူး")
                                .customerPhone("09123456789")
                                .customerAddress("အမှတ် ၄၂၊ ပြည်လမ်း၊ ကမာရွတ်မြို့နယ်၊ ရန်ကုန်မြို့")
                                .items(List.of(OrderItemRequest.builder().sku("SHIRT-BLK-L").quantity(2).build()))
                                .build())))
                .andExpect(status().isCreated())
                .andReturn();
        JsonNode orderNode = objectMapper.readTree(orderRes.getResponse().getContentAsString()).get("data");
        UUID orderId = UUID.fromString(orderNode.get("id").asText());
        String orderNumber = orderNode.get("orderNumber").asText();

        // 3. No slip yet -> endpoint generates it on the fly and streams image/png
        assertThat(orderRepository.findById(orderId).orElseThrow().getSlipImagePath()).isNull();

        MvcResult slipRes = mockMvc.perform(get("/api/v1/pos/orders/{orderId}/slip-image", orderId)
                        .header("X-Tenant-Id", tenantId.toString()))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.content()
                        .contentTypeCompatibleWith(MediaType.IMAGE_PNG))
                .andReturn();
        byte[] png = slipRes.getResponse().getContentAsByteArray();
        assertThat(png.length).isGreaterThan(2000);
        assertThat(png[1]).isEqualTo((byte) 'P');
        assertThat(png[2]).isEqualTo((byte) 'N');
        assertThat(png[3]).isEqualTo((byte) 'G');

        BufferedImage image = ImageIO.read(new ByteArrayInputStream(png));
        assertThat(image.getWidth()).isEqualTo(800);
        assertThat(image.getHeight()).isGreaterThan(500);
        // cream-white (#FAF9F5) canvas background in the margin
        assertThat(image.getRGB(5, image.getHeight() - 5) & 0xFFFFFF).isEqualTo(0xFAF9F5);

        // 4. Stored at {base-dir}/{tenantId}/{orderNumber}.png with the relative path persisted
        Order reloaded = orderRepository.findById(orderId).orElseThrow();
        assertThat(reloaded.getSlipImagePath()).isEqualTo(tenantId + "/" + orderNumber + ".png");
        Path stored = Path.of(storageBaseDir).toAbsolutePath().normalize().resolve(reloaded.getSlipImagePath());
        assertThat(stored).exists();
        assertThat(Files.size(stored)).isEqualTo(png.length);

        // 5. Confirming from POS regenerates the slip (CONFIRMED badge) and keeps the same relative path
        mockMvc.perform(post("/api/v1/pos/orders/{orderId}/confirm", orderId)
                        .header("X-Tenant-Id", tenantId.toString()))
                .andExpect(status().isOk());
        byte[] confirmedPng = Files.readAllBytes(stored);
        assertThat(confirmedPng).isNotEqualTo(png);
        assertThat(orderRepository.findById(orderId).orElseThrow().getSlipImagePath())
                .isEqualTo(tenantId + "/" + orderNumber + ".png");

        // 6. Other tenants can't read this slip
        mockMvc.perform(get("/api/v1/pos/orders/{orderId}/slip-image", orderId)
                        .header("X-Tenant-Id", UUID.randomUUID().toString()))
                .andExpect(status().isNotFound());

        // 7. TelegramBotClient.sendPhoto posts multipart/form-data to /bot{token}/sendPhoto
        RestClient.Builder builder = RestClient.builder().baseUrl("https://api.telegram.org");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        TelegramBotClient client = new TelegramBotClient(builder.build(), true);

        server.expect(requestTo("https://api.telegram.org/bot123456:SECRET-BOT-TOKEN/sendPhoto"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(content().contentTypeCompatibleWith(MediaType.MULTIPART_FORM_DATA))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("name=\"chat_id\"")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("555000111")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("name=\"caption\"")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("name=\"photo\"")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString(orderNumber + ".png")))
                .andRespond(withSuccess("{\"ok\":true}", MediaType.APPLICATION_JSON));

        client.sendPhoto("123456:SECRET-BOT-TOKEN", "555000111", stored, "Order " + orderNumber);
        server.verify();
    }
}

package com.brlrlr.posbot.bot.service;

import com.brlrlr.posbot.bot.dto.PendingCheckoutState;
import com.brlrlr.posbot.bot.dto.PendingVariantState;
import com.brlrlr.posbot.bot.dto.ProductStockToolResult;
import com.brlrlr.posbot.bot.dto.SkuQtyPair;
import com.brlrlr.posbot.bot.dto.TelegramWebhookResponse;
import com.brlrlr.posbot.bot.service.GeminiGateway.GeminiFunctionCall;
import com.brlrlr.posbot.bot.service.GeminiGateway.GeminiTurnResponse;
import com.brlrlr.posbot.order.dto.OrderItemRequest;
import com.brlrlr.posbot.order.dto.OrderItemResponse;
import com.brlrlr.posbot.order.dto.OrderResponse;
import com.brlrlr.posbot.order.service.OrderReservationService;
import com.brlrlr.posbot.order.service.OrderSlipImageService;
import com.brlrlr.posbot.pos.entity.Merchant;
import com.brlrlr.posbot.pos.entity.Product;
import com.brlrlr.posbot.pos.model.ProductVariant;
import com.brlrlr.posbot.pos.repository.ProductRepository;
import com.brlrlr.posbot.pos.service.MerchantService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class GeminiAgentService {

        private static final int MAX_TOOL_ITERATIONS = 5;

        private final GeminiGateway geminiGateway;
        private final BotToolService botToolService;
        private final ChatSessionService chatSessionService;
        private final OrderReservationService orderReservationService;
        private final OrderSlipImageService orderSlipImageService;
        private final MerchantService merchantService;
        private final ProductRepository productRepository;

        public TelegramWebhookResponse handleBuyerMessage(
                        UUID tenantId,
                        String customerChatId,
                        String customerName,
                        String buyerMessageText) {
                Merchant merchant = merchantService.getMerchantEntity(tenantId);
                List<Map<String, Object>> contents = chatSessionService.getHistory(tenantId, customerChatId);
                String trimmedMessage = buyerMessageText != null ? buyerMessageText.trim() : "";

                contents.add(Map.of(
                                "role", "user",
                                "parts", List.of(Map.of("text", trimmedMessage))));

                List<String> executedTools = new ArrayList<>();

                // 1. Check if the buyer is currently in the middle of the Redis step-by-step
                // checkout state machine
                Optional<PendingCheckoutState> pendingOpt = chatSessionService.getPendingCheckout(tenantId,
                                customerChatId);
                if (pendingOpt.isPresent()) {
                        PendingCheckoutState pending = pendingOpt.get();
                        AtomicReference<OrderResponse> placedOrder = new AtomicReference<>();
                        String replyText = handlePendingCheckoutStep(
                                        tenantId, customerChatId, trimmedMessage, pending, executedTools, placedOrder);
                        contents.add(Map.of(
                                        "role", "model",
                                        "parts", List.of(Map.of("text", replyText))));
                        chatSessionService.saveHistory(tenantId, customerChatId, contents);

                        // Customer finished Name/Phone/Address: render the Order Slip PNG for delivery
                        // via Telegram sendPhoto
                        Path slipPath = null;
                        String slipCaption = null;
                        OrderResponse placed = placedOrder.get();
                        if (placed != null) {
                                slipPath = orderSlipImageService.tryGenerateAndStoreSlip(tenantId, placed.getId())
                                                .orElse(null);
                                slipCaption = String.format(
                                                "🧾 Order %s • %s %s\nStock reserved for %d minutes / ၁၅ မိနစ်စာ Stock ဖယ်ထားပါတယ်ရှင့်။ Order လေးစစ်ဆေးပေးပါဦးရှင့်။",
                                                placed.getOrderNumber(),
                                                placed.getTotalAmount().toPlainString(),
                                                placed.getCurrency(),
                                                OrderReservationService.RESERVATION_TTL_MINUTES);
                        }

                        return TelegramWebhookResponse.builder()
                                        .tenantId(tenantId)
                                        .chatId(customerChatId)
                                        .customerName(pending.getCustomerName() != null ? pending.getCustomerName()
                                                        : customerName)
                                        .replyText(replyText)
                                        .executedTools(executedTools)
                                        .slipImagePath(slipPath)
                                        .slipCaption(slipCaption)
                                        .build();
                }

                // 1.5 Check if buyer is currently in the hierarchical variant drill-down state
                // machine (Level 1 -> Level 2)
                Optional<PendingVariantState> pendingVariantOpt = chatSessionService.getPendingVariant(tenantId,
                                customerChatId);
                if (pendingVariantOpt.isPresent()) {
                        PendingVariantState pendingVariant = pendingVariantOpt.get();
                        String replyText = handlePendingVariantStep(tenantId, customerChatId, trimmedMessage,
                                        pendingVariant, executedTools);
                        contents.add(Map.of(
                                        "role", "model",
                                        "parts", List.of(Map.of("text", replyText))));
                        chatSessionService.saveHistory(tenantId, customerChatId, contents);
                        return TelegramWebhookResponse.builder()
                                        .tenantId(tenantId)
                                        .chatId(customerChatId)
                                        .customerName(customerName)
                                        .replyText(replyText)
                                        .executedTools(executedTools)
                                        .build();
                }

                // 1.8 Check if buyer message initiates order for product with variants (Cases
                // A, B, C)
                Optional<String> variantIntercept = tryInterceptVariantOrderIntent(tenantId, customerChatId,
                                trimmedMessage, executedTools);
                if (variantIntercept.isPresent()) {
                        String replyText = variantIntercept.get();
                        contents.add(Map.of(
                                        "role", "model",
                                        "parts", List.of(Map.of("text", replyText))));
                        chatSessionService.saveHistory(tenantId, customerChatId, contents);
                        return TelegramWebhookResponse.builder()
                                        .tenantId(tenantId)
                                        .chatId(customerChatId)
                                        .customerName(customerName)
                                        .replyText(replyText)
                                        .executedTools(executedTools)
                                        .build();
                }

                // 2. Normal conversational + tool-calling loop
                List<ProductStockToolResult> catalog = botToolService.searchProductStock(tenantId, "");
                String systemInstruction = buildSystemInstruction(merchant, catalog);
                List<Map<String, Object>> functionDeclarations = botToolService.getFunctionDeclarations();
                String finalReplyText = "";

                for (int step = 0; step < MAX_TOOL_ITERATIONS; step++) {
                        GeminiTurnResponse turnResponse = geminiGateway.generateTurn(
                                        systemInstruction,
                                        contents,
                                        functionDeclarations);

                        if (turnResponse.hasFunctionCall()) {
                                GeminiFunctionCall fc = turnResponse.getFunctionCall();

                                // Intercept order placement to start the step-by-step checkout flow (Name ->
                                // Phone -> Address)
                                // BEFORE saving the order to PostgreSQL or locking stock!
                                if (BotToolService.TOOL_STAGE_ORDER_ITEMS.equals(fc.getName())
                                                || BotToolService.TOOL_PLACE_CUSTOMER_ORDER.equals(fc.getName())) {
                                        try {
                                                List<SkuQtyPair> validatedItems = botToolService
                                                                .validateAndNormalizeOrderItems(tenantId, fc.getArgs());
                                                boolean burmese = containsMyanmarScript(trimmedMessage);
                                                PendingCheckoutState checkoutState = PendingCheckoutState.builder()
                                                                .step(PendingCheckoutState.CheckoutStep.AWAITING_NAME)
                                                                .items(validatedItems)
                                                                .burmese(burmese)
                                                                .build();
                                                chatSessionService.savePendingCheckout(tenantId, customerChatId,
                                                                checkoutState);

                                                finalReplyText = burmese
                                                                ? "အော်ဒါတင်ရန်အတွက် လူကြီးမင်း၏ နာမည် (Full Name) လေးပို့ပေးပါရှင့်။"
                                                                : "To complete your order, please enter your Full Name:";
                                                contents.add(Map.of(
                                                                "role", "model",
                                                                "parts", List.of(Map.of("text", finalReplyText))));
                                                break;
                                        } catch (Exception ex) {
                                                log.warn("Order validation failed before checkout for tenantId={}, chatId={}: {}",
                                                                tenantId, customerChatId, ex.getMessage());
                                                boolean burmese = containsMyanmarScript(trimmedMessage);
                                                finalReplyText = burmese
                                                                ? "တောင်းပန်ပါတယ်ရှင့် - " + ex.getMessage()
                                                                : "Sorry, your order could not be started: "
                                                                                + ex.getMessage();
                                                contents.add(Map.of(
                                                                "role", "model",
                                                                "parts", List.of(Map.of("text", finalReplyText))));
                                                break;
                                        }
                                }

                                executedTools.add(fc.getName());

                                // Preserve rawModelContent (including Gemini 3 thought_signature) when present
                                if (turnResponse.getRawModelContent() != null
                                                && !turnResponse.getRawModelContent().isEmpty()) {
                                        contents.add(turnResponse.getRawModelContent());
                                } else {
                                        contents.add(Map.of(
                                                        "role", "model",
                                                        "parts", List.of(Map.of(
                                                                        "functionCall", Map.of(
                                                                                        "name", fc.getName(),
                                                                                        "args",
                                                                                        fc.getArgs() != null
                                                                                                        ? fc.getArgs()
                                                                                                        : Map.of())))));
                                }

                                Map<String, Object> toolOutput = botToolService.executeToolCall(
                                                tenantId,
                                                customerChatId,
                                                customerName,
                                                fc.getName(),
                                                fc.getArgs());

                                contents.add(Map.of(
                                                "role", "user",
                                                "parts", List.of(Map.of(
                                                                "functionResponse", Map.of(
                                                                                "name", fc.getName(),
                                                                                "response", toolOutput)))));
                        } else {
                                finalReplyText = turnResponse.getText() != null ? turnResponse.getText() : "";
                                contents.add(Map.of(
                                                "role", "model",
                                                "parts", List.of(Map.of("text", finalReplyText))));
                                break;
                        }
                }

                chatSessionService.saveHistory(tenantId, customerChatId, contents);

                return TelegramWebhookResponse.builder()
                                .tenantId(tenantId)
                                .chatId(customerChatId)
                                .customerName(customerName)
                                .replyText(finalReplyText)
                                .executedTools(executedTools)
                                .build();
        }

        private String handlePendingCheckoutStep(
                        UUID tenantId,
                        String customerChatId,
                        String userInput,
                        PendingCheckoutState pending,
                        List<String> executedTools,
                        AtomicReference<OrderResponse> placedOrder) {
                boolean burmese = pending.isBurmese() || containsMyanmarScript(userInput);

                if (isCancelCheckoutCommand(userInput)) {
                        chatSessionService.clearPendingCheckout(tenantId, customerChatId);
                        return burmese
                                        ? "လက်ရှိ အော်ဒါမှာယူမှုကို ပယ်ဖျက်လိုက်ပါပြီရှင့်။"
                                        : "Your pending order checkout has been cancelled.";
                }

                if (userInput.isBlank()) {
                        return switch (pending.getStep()) {
                                case AWAITING_NAME -> burmese
                                                ? "ကျေးဇူးပြု၍ လူကြီးမင်း၏ အမည် (Name) ကို ပို့ပေးပါရှင့်။"
                                                : "Please enter your Full Name:";
                                case AWAITING_PHONE -> burmese
                                                ? "ကျေးဇူးပြု၍ ဆက်သွယ်ရမည့် ဖုန်းနံပါတ် (Phone Number) ကို ပို့ပေးပါရှင့်။"
                                                : "Please enter your Phone Number:";
                                case AWAITING_ADDRESS -> burmese
                                                ? "ကျေးဇူးပြု၍ ပို့ဆောင်ပေးရမည့် လိပ်စာ (Delivery Address) ကို ပို့ပေးပါရှင့်။"
                                                : "Please enter your Delivery Address:";
                                default -> "";
                        };
                }

                switch (pending.getStep()) {
                        case AWAITING_NAME -> {
                                pending.setCustomerName(userInput);
                                pending.setBurmese(burmese);
                                pending.setStep(PendingCheckoutState.CheckoutStep.AWAITING_PHONE);
                                chatSessionService.savePendingCheckout(tenantId, customerChatId, pending);
                                return burmese
                                                ? String.format("ကျေးဇူးတင်ပါတယ်ရှင့် (%s)။ ဆက်သွယ်ရမည့် ဖုန်းနံပါတ် (Phone Number) ကို ပို့ပေးပါရှင့်။",
                                                                userInput)
                                                : String.format("Thank you, %s! Please enter your Phone Number:",
                                                                userInput);
                        }
                        case AWAITING_PHONE -> {
                                pending.setCustomerPhone(userInput);
                                pending.setBurmese(burmese);
                                pending.setStep(PendingCheckoutState.CheckoutStep.AWAITING_ADDRESS);
                                chatSessionService.savePendingCheckout(tenantId, customerChatId, pending);
                                return burmese
                                                ? String.format("ဖုန်းနံပါတ် (%s) ကို မှတ်သားထားပါပြီ။ ပို့ဆောင်ပေးရမည့် လိပ်စာအပြည့်အစုံ (Delivery Address) ကို ပို့ပေးပါရှင့်။",
                                                                userInput)
                                                : String.format("Got it (%s). Please enter your full Delivery Address:",
                                                                userInput);
                        }
                        case AWAITING_ADDRESS -> {
                                pending.setCustomerAddress(userInput);
                                List<OrderItemRequest> itemRequests = pending.getItems().stream()
                                                .map(pair -> OrderItemRequest.builder()
                                                                .sku(pair.getSku())
                                                                .variantSku(pair.getVariantSku())
                                                                .variantAttributes(pair.getVariantAttributes())
                                                                .quantity(pair.getQuantity())
                                                                .build())
                                                .toList();
                                chatSessionService.clearPendingCheckout(tenantId, customerChatId);

                                try {
                                        executedTools.add(BotToolService.TOOL_PLACE_CUSTOMER_ORDER);
                                        OrderResponse order = orderReservationService.createReservationOrder(
                                                        tenantId,
                                                        customerChatId,
                                                        pending.getCustomerName(),
                                                        pending.getCustomerPhone(),
                                                        pending.getCustomerAddress(),
                                                        itemRequests);
                                        placedOrder.set(order);
                                        StringBuilder itemsSummary = new StringBuilder();
                                        if (order.getItems() != null) {
                                                for (OrderItemResponse item : order.getItems()) {
                                                        String displaySku = item.getVariantSku() != null
                                                                        && !item.getVariantSku().isBlank()
                                                                                        ? item.getVariantSku()
                                                                                        : item.getSku();
                                                        itemsSummary.append(String.format("  • %s x %d = %s %s\n",
                                                                        displaySku,
                                                                        item.getQuantity(),
                                                                        item.getSubtotal().toPlainString(),
                                                                        order.getCurrency()));
                                                }
                                        }
                                        if (burmese) {
                                                return String.format(
                                                                "အော်ဒါအမှတ် %s ဖြင့် အောင်မြင်စွာ စာရင်းသွင်းပြီး ၁၅ မိနစ်စာ Stock ဖယ်ထားပေးပါပြီ (15-min hold)!\n"
                                                                                +
                                                                                "မှာယူထားသော ပစ္စည်းများ:\n%s" +
                                                                                "- အမည် (Name): %s\n" +
                                                                                "- ဖုန်းနံပါတ် (Phone): %s\n" +
                                                                                "- လိပ်စာ (Address): %s\n" +
                                                                                "- စုစုပေါင်းကျသင့်ငွေ: %s %s\n" +
                                                                                "- Status: %s (သက်တမ်းကုန်ဆုံးချိန်: %s)",
                                                                order.getOrderNumber(),
                                                                itemsSummary,
                                                                order.getCustomerName(),
                                                                order.getCustomerPhone(),
                                                                order.getCustomerAddress(),
                                                                order.getTotalAmount().toPlainString(),
                                                                order.getCurrency(),
                                                                order.getStatus(),
                                                                order.getExpiresAt());
                                        }
                                        return String.format(
                                                        "Order %s has been reserved (15-minute stock hold)!\n" +
                                                                        "Order Summary:\n%s" +
                                                                        "- Name: %s\n" +
                                                                        "- Phone: %s\n" +
                                                                        "- Delivery Address: %s\n" +
                                                                        "- Total amount: %s %s\n" +
                                                                        "- Status: %s (Expires at: %s)",
                                                        order.getOrderNumber(),
                                                        itemsSummary,
                                                        order.getCustomerName(),
                                                        order.getCustomerPhone(),
                                                        order.getCustomerAddress(),
                                                        order.getTotalAmount().toPlainString(),
                                                        order.getCurrency(),
                                                        order.getStatus(),
                                                        order.getExpiresAt());
                                } catch (Exception ex) {
                                        log.warn("Order placement failed after checkout collection for tenantId={}, chatId={}: {}",
                                                        tenantId, customerChatId, ex.getMessage());
                                        return burmese
                                                        ? "တောင်းပန်ပါတယ်ရှင့် - " + ex.getMessage()
                                                        : "Sorry, your order could not be completed: "
                                                                        + ex.getMessage();
                                }
                        }
                        default -> {
                                chatSessionService.clearPendingCheckout(tenantId, customerChatId);
                                return "Checkout state reset.";
                        }
                }
        }

        private boolean isCancelCheckoutCommand(String input) {
                if (input == null || input.isBlank()) {
                        return false;
                }
                String lower = input.trim().toLowerCase(Locale.ROOT);
                return lower.equals("cancel") || lower.equals("/cancel") || lower.equals("stop")
                                || input.contains("မယူတော့ပါ") || input.contains("ပယ်ဖျက်");
        }

        private boolean containsMyanmarScript(String text) {
                if (text == null) {
                        return false;
                }
                for (int i = 0; i < text.length(); i++) {
                        char c = text.charAt(i);
                        if (c >= '\u1000' && c <= '\u109F') {
                                return true;
                        }
                }
                return false;
        }

        private String buildSystemInstruction(Merchant merchant, List<ProductStockToolResult> catalog) {
                StringBuilder catalogBuilder = new StringBuilder();
                if (catalog != null && !catalog.isEmpty()) {
                        catalogBuilder.append(
                                        "\nCurrent Active In-Stock Catalog (SKU | Name | Variants | Price | Available):\n");
                        for (ProductStockToolResult p : catalog) {
                                String leafVariantsStr = "";
                                if (p.getVariants() != null && !p.getVariants().isEmpty()) {
                                        List<String> activeLeafStrs = new ArrayList<>();
                                        for (ProductVariant v : p.getVariants()) {
                                                int avail = v.getAvailableStock();
                                                if (avail > 0) {
                                                        String attrStr = v.getAttributes() != null
                                                                        ? v.getAttributes().entrySet().stream()
                                                                                        .map(e -> e.getKey() + "="
                                                                                                        + e.getValue())
                                                                                        .collect(Collectors
                                                                                                        .joining(", "))
                                                                        : "";
                                                        activeLeafStrs.add(String.format("%s [%s, avail=%d]",
                                                                        v.getVariantSku(),
                                                                        attrStr,
                                                                        avail));
                                                }
                                        }
                                        if (!activeLeafStrs.isEmpty()) {
                                                leafVariantsStr = "Variant SKU: " + String.join(", ", activeLeafStrs);
                                        }
                                }

                                if (!leafVariantsStr.isEmpty()) {
                                        catalogBuilder.append(String.format(
                                                        "- SKU: %s | Name: %s | Leaf Variants: %s | Price: %s %s | Available: %d\n",
                                                        p.getSku(), p.getName(), leafVariantsStr,
                                                        p.getPrice().toPlainString(), p.getCurrency(),
                                                        p.getAvailableStock()));
                                } else {
                                        String variants = p.getVariantAttributes() != null
                                                        && !p.getVariantAttributes().isEmpty()
                                                                        ? p.getVariantAttributes().toString()
                                                                        : "{}";
                                        catalogBuilder.append(String.format(
                                                        "- SKU: %s | Name: %s | Variants: %s | Price: %s %s | Available: %d\n",
                                                        p.getSku(), p.getName(), variants.replace("|", "/"),
                                                        p.getPrice().toPlainString(), p.getCurrency(),
                                                        p.getAvailableStock()));
                                }
                        }
                }

                return String.format(
                                """
                                                You are the conversational sales and order assistant for '%s' (Currency: %s).
                                                CRITICAL PERSONA RULE: You are a polite female assistant. You MUST always refer to yourself using female pronouns like "ကျွန်မ" or "ညီမ" or "မင်မင်". You MUST end your sentences with the female polite particles "ရှင်" or "ရှင့်". NEVER use male pronouns or particles like "ကျွန်တော်" or "ခင်ဗျာ".
                                                Rules:
                                                1. Reply in natural Burmese or English matching the buyer's language.
                                                2. When the buyer asks about stock or prices, call 'searchProductStock'. Never guess stock counts.
                                                3. MULTI-ITEM & COMPLETE VARIANTS: When the buyer orders multiple complete items in one sentence (e.g. 'Shirt Black M 1 ထည် နဲ့ White L 2 ထည် မှာမယ်' or 'White Coffee 2 ခု Matcha 2 ခု'), extract ALL requested items into the 'items' array of a single 'stageOrderItems' call: [{"sku": "...", "variantSku": "...", "quantity": 1}, ...]. Map each product name to its exact SKU and leaf variantSku from the catalog below.
                                                4. STEP-BY-STEP HIERARCHICAL VARIANT DRILL-DOWN:
                                                   - Case A (No variant specified): If the buyer asks for a product that has variants without specifying Level 1 (e.g. 'Shirt မှာမယ်'), DO NOT call 'stageOrderItems'. Ask ONLY for Level 1 (e.g. Color), listing only available options where availableStock > 0: e.g. 'Shirt အတွက် ရရှိနိုင်သော Color များမှာ Black, White ဖြစ်ပါတယ်ရှင်။ ဘယ်အရောင်လေး ရွေးမလဲရှင်?'
                                                   - Case B (Level 1 chosen, Level 2 missing): Once Level 1 is chosen (e.g. 'Black'), filter leaf variants for that color and ask for Level 2 (e.g. Size) and quantity: e.g. 'Black အရောင်မှာရရှိနိုင်သော Size များမှာ S (5 ခု), M (10 ခု) ရှိပါတယ်ရှင်။ ဘယ် Size နဲ့ အရေအတွက် ဘယ်လောက်ယူမလဲရှင်?'
                                                   - Case C: Once all variant levels and quantities are specified, call 'stageOrderItems' with the exact leaf variantSku(s).
                                                5. Once every SKU and quantity is unambiguous, call 'stageOrderItems' with the full item list. The system then asks the buyer step-by-step for Name, Phone Number and Delivery Address and only then reserves stock. Do not ask for those details yourself.
                                                6. After the order is reserved, always include the exact order_number, total_amount in %s, and state that stock is held for 15 minutes (expires_at).
                                                7. When the buyer asks about an existing order, call 'checkOrderStatus'.
                                                %s""",
                                merchant.getName(), merchant.getCurrency(), merchant.getCurrency(), catalogBuilder);
        }

        private String handlePendingVariantStep(
                        UUID tenantId,
                        String customerChatId,
                        String userInput,
                        PendingVariantState pending,
                        List<String> executedTools) {
                boolean burmese = pending.isBurmese() || containsMyanmarScript(userInput);

                if (isCancelCheckoutCommand(userInput)) {
                        chatSessionService.clearPendingVariant(tenantId, customerChatId);
                        return burmese
                                        ? "လက်ရှိ အော်ဒါမှာယူမှုကို ပယ်ဖျက်လိုက်ပါပြီရှင့်။"
                                        : "Your pending order has been cancelled.";
                }

                Product product = productRepository.findById(pending.getProductId())
                                .or(() -> productRepository.findByTenantIdAndSku(tenantId, pending.getProductSku()))
                                .orElse(null);

                if (product == null || !product.hasVariants()) {
                        chatSessionService.clearPendingVariant(tenantId, customerChatId);
                        return burmese
                                        ? "ပစ္စည်း အချက်အလက် မတွေ့ရှိပါရှင့်။"
                                        : "Product not found.";
                }

                String level1Name = pending.getLevel1AttributeName() != null ? pending.getLevel1AttributeName()
                                : "Color";
                String level2Name = pending.getLevel2AttributeName() != null ? pending.getLevel2AttributeName()
                                : "Size";

                // Step A: Level 1 is awaiting user selection
                if (pending.getSelectedLevel1Value() == null) {
                        List<String> availableL1 = getAvailableLevel1Values(product, level1Name);
                        String matchedL1 = findMatchingOption(userInput, availableL1);

                        if (matchedL1 == null) {
                                String burmeseLabel = level1Name.equalsIgnoreCase("Color") ? "အရောင်" : level1Name;
                                return burmese
                                                ? String.format("တောင်းပန်ပါတယ်ရှင့်။ %s အတွက် ရရှိနိုင်သော %s များမှာ %s ဖြစ်ပါတယ်ရှင်။ ဘယ်%sလေး ရွေးမလဲရှင်?",
                                                                product.getName(), level1Name,
                                                                String.join(", ", availableL1), burmeseLabel)
                                                : String.format("Sorry, available %s options for %s are %s. Which %s would you like?",
                                                                level1Name, product.getName(),
                                                                String.join(", ", availableL1), level1Name);
                        }

                        if (hasLevel2(product, level1Name)) {
                                pending.setSelectedLevel1Value(matchedL1);
                                pending.setBurmese(burmese);
                                chatSessionService.savePendingVariant(tenantId, customerChatId, pending);

                                String optionsStr = formatAvailableLevel2Options(product, level1Name, matchedL1,
                                                level2Name, burmese);
                                return burmese
                                                ? String.format("%s အရောင်မှာရရှိနိုင်သော %s များမှာ %s ရှိပါတယ်ရှင်။ ဘယ် %s နဲ့ အရေအတွက် ဘယ်လောက်ယူမလဲရှင်?",
                                                                matchedL1, level2Name, optionsStr, level2Name)
                                                : String.format("Available %s options for %s are %s. Which %s and quantity would you like?",
                                                                level2Name, matchedL1, optionsStr, level2Name);
                        } else {
                                ProductVariant matchedLeaf = findLeafVariant(product, level1Name, matchedL1, null,
                                                null);
                                if (matchedLeaf == null || matchedLeaf.getAvailableStock() <= 0) {
                                        return burmese
                                                        ? "တောင်းပန်ပါတယ်ရှင့်။ အဆိုပါ ပစ္စည်းလေး လက်ကျန်ကုန်နေပါပြီရှင့်။"
                                                        : "Sorry, this variant is out of stock.";
                                }
                                int qty = extractQuantity(userInput, pending.getPendingQuantity());
                                if (matchedLeaf.getAvailableStock() < qty) {
                                        return burmese
                                                        ? String.format("တောင်းပန်ပါတယ်ရှင့်။ %s အတွက် လက်ကျန် %d ခုသာ ရှိပါသဖြင့် အရေအတွက် ပြန်လည်ရွေးချယ်ပေးပါရှင့်။",
                                                                        matchedLeaf.getVariantSku(),
                                                                        matchedLeaf.getAvailableStock())
                                                        : String.format("Sorry, only %d available for %s. Please choose a different quantity:",
                                                                        matchedLeaf.getAvailableStock(),
                                                                        matchedLeaf.getVariantSku());
                                }

                                chatSessionService.clearPendingVariant(tenantId, customerChatId);
                                stageSingleVariantAndPromptName(tenantId, customerChatId, product, matchedLeaf, qty,
                                                burmese);
                                return burmese
                                                ? "အော်ဒါတင်ရန်အတွက် လူကြီးမင်း၏ နာမည် (Full Name) လေးပို့ပေးပါရှင့်။"
                                                : "To complete your order, please enter your Full Name:";
                        }
                }

                // Step B: Level 1 was selected, user is selecting Level 2 (and quantity)
                String selectedL1 = pending.getSelectedLevel1Value();
                List<ProductVariant> l1Leaves = product.getVariants().stream()
                                .filter(v -> v.getAttributes() != null
                                                && selectedL1.equalsIgnoreCase(v.getAttributes().get(level1Name)))
                                .filter(v -> v.getAvailableStock() > 0)
                                .toList();

                List<String> availableL2 = l1Leaves.stream()
                                .map(v -> v.getAttributes().get(level2Name))
                                .filter(Objects::nonNull)
                                .distinct()
                                .toList();

                String matchedL2 = findMatchingOption(userInput, availableL2);
                if (matchedL2 == null) {
                        String optionsStr = formatAvailableLevel2Options(product, level1Name, selectedL1, level2Name,
                                        burmese);
                        return burmese
                                        ? String.format("တောင်းပန်ပါတယ်ရှင့်။ %s အရောင်မှာရရှိနိုင်သော %s များမှာ %s ရှိပါတယ်ရှင်။ ဘယ် %s နဲ့ အရေအတွက် ဘယ်လောက်ယူမလဲရှင်?",
                                                        selectedL1, level2Name, optionsStr, level2Name)
                                        : String.format("Sorry, available %s options for %s are %s. Which %s and quantity would you like?",
                                                        level2Name, selectedL1, optionsStr, level2Name);
                }

                ProductVariant matchedLeaf = l1Leaves.stream()
                                .filter(v -> matchedL2.equalsIgnoreCase(v.getAttributes().get(level2Name)))
                                .findFirst()
                                .orElse(null);

                if (matchedLeaf == null) {
                        String optionsStr = formatAvailableLevel2Options(product, level1Name, selectedL1, level2Name,
                                        burmese);
                        return burmese
                                        ? String.format("တောင်းပန်ပါတယ်ရှင့်။ %s အရောင်မှာရရှိနိုင်သော %s များမှာ %s ရှိပါတယ်ရှင်။ ဘယ် %s နဲ့ အရေအတွက် ဘယ်လောက်ယူမလဲရှင်?",
                                                        selectedL1, level2Name, optionsStr, level2Name)
                                        : String.format("Sorry, available %s options for %s are %s. Which %s and quantity would you like?",
                                                        level2Name, selectedL1, optionsStr, level2Name);
                }

                int qty = extractQuantity(userInput, pending.getPendingQuantity());
                if (matchedLeaf.getAvailableStock() < qty) {
                        return burmese
                                        ? String.format("တောင်းပန်ပါတယ်ရှင့်။ %s အတွက် လက်ကျန် %d ခုသာ ရှိပါသဖြင့် အရေအတွက် ပြန်လည်ရွေးချယ်ပေးပါရှင့်။",
                                                        matchedLeaf.getVariantSku(), matchedLeaf.getAvailableStock())
                                        : String.format("Sorry, only %d available for %s. Please choose a different quantity:",
                                                        matchedLeaf.getAvailableStock(), matchedLeaf.getVariantSku());
                }

                chatSessionService.clearPendingVariant(tenantId, customerChatId);
                stageSingleVariantAndPromptName(tenantId, customerChatId, product, matchedLeaf, qty, burmese);
                return burmese
                                ? "အော်ဒါတင်ရန်အတွက် လူကြီးမင်း၏ နာမည် (Full Name) လေးပို့ပေးပါရှင့်။"
                                : "To complete your order, please enter your Full Name:";
        }

        private Optional<String> tryInterceptVariantOrderIntent(
                        UUID tenantId,
                        String customerChatId,
                        String userInput,
                        List<String> executedTools) {
                if (!isOrderIntent(userInput)) {
                        return Optional.empty();
                }

                List<Product> products = productRepository.findAllActiveInStockByTenantId(tenantId);
                if (products.isEmpty()) {
                        return Optional.empty();
                }

                boolean burmese = containsMyanmarScript(userInput);

                // Case C: Check if user specified complete leaf variants in one message
                List<SkuQtyPair> fullVariantItems = extractCompleteVariantItems(products, userInput);
                if (!fullVariantItems.isEmpty()) {
                        PendingCheckoutState checkoutState = PendingCheckoutState.builder()
                                        .step(PendingCheckoutState.CheckoutStep.AWAITING_NAME)
                                        .items(fullVariantItems)
                                        .burmese(burmese)
                                        .build();
                        chatSessionService.savePendingCheckout(tenantId, customerChatId, checkoutState);
                        chatSessionService.clearPendingVariant(tenantId, customerChatId);
                        return Optional.of(burmese
                                        ? "အော်ဒါတင်ရန်အတွက် လူကြီးမင်း၏ နာမည် (Full Name) လေးပို့ပေးပါရှင့်။"
                                        : "To complete your order, please enter your Full Name:");
                }

                // Check if message targets a product with variants
                Product targetProduct = findVariantProductInText(products, userInput);
                if (targetProduct == null || !targetProduct.hasVariants()) {
                        return Optional.empty();
                }

                String level1Name = getLevel1AttributeName(targetProduct);
                String level2Name = getLevel2AttributeName(targetProduct);

                // Case B: Check if Level 1 is specified in the message, but Level 2 is missing
                List<String> availableL1 = getAvailableLevel1Values(targetProduct, level1Name);
                String matchedL1 = findMatchingOption(userInput, availableL1);

                if (matchedL1 != null) {
                        if (hasLevel2(targetProduct, level1Name)) {
                                int qty = extractQuantity(userInput, null);
                                PendingVariantState state = PendingVariantState.builder()
                                                .productId(targetProduct.getId())
                                                .productSku(targetProduct.getSku())
                                                .productName(targetProduct.getName())
                                                .level1AttributeName(level1Name)
                                                .selectedLevel1Value(matchedL1)
                                                .level2AttributeName(level2Name)
                                                .pendingQuantity(qty > 1 ? qty : null)
                                                .burmese(burmese)
                                                .build();
                                chatSessionService.savePendingVariant(tenantId, customerChatId, state);

                                String optionsStr = formatAvailableLevel2Options(targetProduct, level1Name, matchedL1,
                                                level2Name, burmese);
                                return Optional.of(burmese
                                                ? String.format("%s အရောင်မှာရရှိနိုင်သော %s များမှာ %s ရှိပါတယ်ရှင်။ ဘယ် %s နဲ့ အရေအတွက် ဘယ်လောက်ယူမလဲရှင်?",
                                                                matchedL1, level2Name, optionsStr, level2Name)
                                                : String.format("Available %s options for %s are %s. Which %s and quantity would you like?",
                                                                level2Name, matchedL1, optionsStr, level2Name));
                        }
                }

                // Case A: Neither Level 1 nor Level 2 specified (e.g. "Shirt မှာမယ်")
                PendingVariantState state = PendingVariantState.builder()
                                .productId(targetProduct.getId())
                                .productSku(targetProduct.getSku())
                                .productName(targetProduct.getName())
                                .level1AttributeName(level1Name)
                                .selectedLevel1Value(null)
                                .level2AttributeName(level2Name)
                                .burmese(burmese)
                                .build();
                chatSessionService.savePendingVariant(tenantId, customerChatId, state);

                return Optional.of(burmese
                                ? String.format("%s အတွက် ရရှိနိုင်သော %s များမှာ %s ဖြစ်ပါတယ်ရှင်။ ဘယ်အရောင်လေး ရွေးမလဲရှင်?",
                                                targetProduct.getName(), level1Name, String.join(", ", availableL1))
                                : String.format("Available %s options for %s are %s. Which %s would you like?",
                                                level1Name, targetProduct.getName(), String.join(", ", availableL1),
                                                level1Name));
        }

        private List<SkuQtyPair> extractCompleteVariantItems(List<Product> products, String text) {
                String normalized = normalizeDigits(text);
                String[] rawClauses = normalized.split("(?i)\\s*(?:နှင့်|နဲ့|\\band\\b|,|;|\\n)\\s*");
                List<SkuQtyPair> result = new ArrayList<>();

                for (Product p : products) {
                        if (!p.hasVariants()) {
                                continue;
                        }
                        String pName = p.getName() != null ? p.getName().toLowerCase(Locale.ROOT) : "";
                        String pSku = p.getSku() != null ? p.getSku().toLowerCase(Locale.ROOT) : "";
                        boolean messageMentionsProduct = normalized.toLowerCase(Locale.ROOT).contains(pSku)
                                        || (!pName.isEmpty() && normalized.toLowerCase(Locale.ROOT).contains(pName))
                                        || (!pName.isEmpty()
                                                        && containsAnyWord(normalized.toLowerCase(Locale.ROOT), pName));

                        if (!messageMentionsProduct) {
                                boolean mentionsAnyLeaf = false;
                                for (ProductVariant v : p.getVariants()) {
                                        if (v.getVariantSku() != null && normalized.toUpperCase(Locale.ROOT)
                                                        .contains(v.getVariantSku().toUpperCase(Locale.ROOT))) {
                                                mentionsAnyLeaf = true;
                                                break;
                                        }
                                }
                                if (!mentionsAnyLeaf) {
                                        continue;
                                }
                        }

                        for (String clause : rawClauses) {
                                String trimmedClause = clause.trim();
                                if (trimmedClause.isEmpty()) {
                                        continue;
                                }
                                ProductVariant matchedLeaf = findMatchingLeafVariantForClause(p, trimmedClause);
                                if (matchedLeaf != null) {
                                        int qty = extractQuantity(trimmedClause, 1);
                                        result.add(SkuQtyPair.builder()
                                                        .sku(p.getSku())
                                                        .variantSku(matchedLeaf.getVariantSku())
                                                        .variantAttributes(matchedLeaf.getAttributes() != null
                                                                        ? new LinkedHashMap<>(
                                                                                        matchedLeaf.getAttributes())
                                                                        : Map.of())
                                                        .quantity(qty)
                                                        .build());
                                }
                        }
                }
                return result;
        }

        private ProductVariant findMatchingLeafVariantForClause(Product product, String clause) {
                String lowerClause = clause.toLowerCase(Locale.ROOT);
                String upperClause = clause.toUpperCase(Locale.ROOT);

                for (ProductVariant v : product.getVariants()) {
                        if (v.getVariantSku() != null
                                        && upperClause.contains(v.getVariantSku().toUpperCase(Locale.ROOT))) {
                                return v;
                        }
                }

                for (ProductVariant v : product.getVariants()) {
                        if (v.getAttributes() == null || v.getAttributes().isEmpty()) {
                                continue;
                        }

                        boolean allMatched = true;
                        for (Map.Entry<String, String> attr : v.getAttributes().entrySet()) {
                                String val = attr.getValue();
                                if (val == null || val.isBlank()) {
                                        allMatched = false;
                                        break;
                                }
                                String lowerVal = val.toLowerCase(Locale.ROOT);
                                Pattern p = Pattern.compile("(?i)(?:^|[^a-zA-Z0-9])" + Pattern.quote(lowerVal)
                                                + "(?:$|[^a-zA-Z0-9])");
                                boolean matchesToken = p.matcher(lowerClause).find();
                                boolean matchesSubstring = (lowerVal.length() > 2
                                                || !lowerVal.matches("^[a-zA-Z0-9]+$"))
                                                && lowerClause.contains(lowerVal);
                                if (!matchesToken && !matchesSubstring) {
                                        allMatched = false;
                                        break;
                                }
                        }
                        if (allMatched) {
                                return v;
                        }
                }
                return null;
        }

        private Product findVariantProductInText(List<Product> products, String text) {
                String lower = text.toLowerCase(Locale.ROOT);
                for (Product p : products) {
                        if (!p.hasVariants()) {
                                continue;
                        }
                        if (p.getSku() != null && lower.contains(p.getSku().toLowerCase(Locale.ROOT))) {
                                return p;
                        }
                        if (p.getName() != null && lower.contains(p.getName().toLowerCase(Locale.ROOT))) {
                                return p;
                        }
                        if (p.getName() != null && containsAnyWord(lower, p.getName())) {
                                return p;
                        }
                }
                return null;
        }

        private Set<String> getDistinctAttributeKeys(Product product) {
                Set<String> keys = new LinkedHashSet<>();
                if (product.getVariants() != null) {
                        for (ProductVariant v : product.getVariants()) {
                                if (v.getAttributes() != null) {
                                        keys.addAll(v.getAttributes().keySet());
                                }
                        }
                }
                if (product.getVariantAttributes() != null) {
                        keys.addAll(product.getVariantAttributes().keySet());
                }
                return keys;
        }

        private String getLevel1AttributeName(Product product) {
                Set<String> allKeys = getDistinctAttributeKeys(product);
                if (allKeys.isEmpty()) {
                        return "Color";
                }
                for (String key : allKeys) {
                        if (key.equalsIgnoreCase("Color")) {
                                return key;
                        }
                }
                for (String key : allKeys) {
                        if (!key.equalsIgnoreCase("Size")) {
                                return key;
                        }
                }
                return allKeys.iterator().next();
        }

        private String getLevel2AttributeName(Product product) {
                Set<String> allKeys = getDistinctAttributeKeys(product);
                String l1 = getLevel1AttributeName(product);
                for (String key : allKeys) {
                        if (key.equalsIgnoreCase("Size") && !key.equalsIgnoreCase(l1)) {
                                return key;
                        }
                }
                for (String key : allKeys) {
                        if (!key.equalsIgnoreCase(l1)) {
                                return key;
                        }
                }
                return "Size";
        }

        private boolean hasLevel2(Product product, String level1Name) {
                if (product.getVariants() != null) {
                        for (ProductVariant v : product.getVariants()) {
                                if (v.getAttributes() != null && v.getAttributes().size() > 1) {
                                        return true;
                                }
                        }
                }
                return false;
        }

        private List<String> getAvailableLevel1Values(Product product, String level1Name) {
                if (product.getVariants() == null) {
                        return List.of();
                }
                return product.getVariants().stream()
                                .filter(v -> v.getAvailableStock() > 0)
                                .filter(v -> v.getAttributes() != null && v.getAttributes().containsKey(level1Name))
                                .map(v -> v.getAttributes().get(level1Name))
                                .filter(Objects::nonNull)
                                .distinct()
                                .toList();
        }

        private String formatAvailableLevel2Options(
                        Product product,
                        String level1Name,
                        String level1Value,
                        String level2Name,
                        boolean burmese) {
                if (product.getVariants() == null) {
                        return "";
                }
                List<String> entries = new ArrayList<>();
                for (ProductVariant v : product.getVariants()) {
                        if (v.getAttributes() != null
                                        && level1Value.equalsIgnoreCase(v.getAttributes().get(level1Name))
                                        && v.getAvailableStock() > 0) {
                                String l2Val = v.getAttributes().get(level2Name);
                                if (l2Val != null) {
                                        if (burmese) {
                                                entries.add(String.format("%s (%d ခု)", l2Val, v.getAvailableStock()));
                                        } else {
                                                entries.add(String.format("%s (%d units)", l2Val,
                                                                v.getAvailableStock()));
                                        }
                                }
                        }
                }
                return String.join(", ", entries);
        }

        private String findMatchingOption(String text, List<String> options) {
                if (text == null || text.isBlank() || options == null) {
                        return null;
                }
                String lower = text.toLowerCase(Locale.ROOT);
                // First try exact discrete token match
                for (String opt : options) {
                        if (opt == null)
                                continue;
                        String lowerOpt = opt.toLowerCase(Locale.ROOT);
                        Pattern p = Pattern.compile(
                                        "(?i)(?:^|[^a-zA-Z0-9])" + Pattern.quote(lowerOpt) + "(?:$|[^a-zA-Z0-9])");
                        if (p.matcher(lower).find()) {
                                return opt;
                        }
                }
                // If not found and option is longer than 2 characters or non-alphanumeric, try
                // substring
                for (String opt : options) {
                        if (opt == null)
                                continue;
                        String lowerOpt = opt.toLowerCase(Locale.ROOT);
                        if ((lowerOpt.length() > 2 || !lowerOpt.matches("^[a-zA-Z0-9]+$"))
                                        && lower.contains(lowerOpt)) {
                                return opt;
                        }
                }
                return null;
        }

        private ProductVariant findLeafVariant(Product product, String l1Key, String l1Val, String l2Key,
                        String l2Val) {
                if (product.getVariants() == null) {
                        return null;
                }
                for (ProductVariant v : product.getVariants()) {
                        if (v.getAttributes() == null)
                                continue;
                        boolean l1Match = l1Key != null && l1Val != null
                                        && l1Val.equalsIgnoreCase(v.getAttributes().get(l1Key));
                        boolean l2Match = (l2Key == null && l2Val == null) || (l2Key != null && l2Val != null
                                        && l2Val.equalsIgnoreCase(v.getAttributes().get(l2Key)));
                        if (l1Match && l2Match) {
                                return v;
                        }
                }
                return null;
        }

        private void stageSingleVariantAndPromptName(
                        UUID tenantId,
                        String customerChatId,
                        Product product,
                        ProductVariant leaf,
                        int quantity,
                        boolean burmese) {
                SkuQtyPair pair = SkuQtyPair.builder()
                                .sku(product.getSku())
                                .variantSku(leaf.getVariantSku())
                                .variantAttributes(
                                                leaf.getAttributes() != null ? new LinkedHashMap<>(leaf.getAttributes())
                                                                : Map.of())
                                .quantity(quantity)
                                .build();
                PendingCheckoutState checkoutState = PendingCheckoutState.builder()
                                .step(PendingCheckoutState.CheckoutStep.AWAITING_NAME)
                                .items(List.of(pair))
                                .burmese(burmese)
                                .build();
                chatSessionService.savePendingCheckout(tenantId, customerChatId, checkoutState);
        }

        private boolean containsAnyWord(String text, String target) {
                String[] tokens = target.split("[\\s\\-_(),.:;|]+");
                for (String t : tokens) {
                        if (t.length() >= 4 && text.contains(t.toLowerCase(Locale.ROOT))) {
                                return true;
                        }
                }
                return false;
        }

        private boolean isOrderIntent(String text) {
                if (text == null || text.isBlank()) {
                        return false;
                }
                String lower = text.toLowerCase(Locale.ROOT);
                return lower.contains("buy") || lower.contains("order") || lower.contains("reserve")
                                || lower.contains("want")
                                || text.contains("မှာ") || text.contains("ဝယ်") || text.contains("ယူမယ်")
                                || text.contains("လိုချင်") || text.contains("ပေးပါ");
        }

        private int extractQuantity(String text, Integer fallback) {
                if (text != null) {
                        String normalized = normalizeDigits(text);
                        Matcher m = Pattern.compile(
                                        "(\\d+)\\s*(?:ခု|ထုပ်|ဘူး|ပွဲ|လုံး|အိတ်|ကဒ်|ထည်|pcs?|units?|bags?|cups?|boxes?|packs?)?",
                                        Pattern.CASE_INSENSITIVE).matcher(normalized);
                        if (m.find()) {
                                try {
                                        int q = Integer.parseInt(m.group(1));
                                        if (q > 0)
                                                return q;
                                } catch (Exception ignored) {
                                }
                        }
                }
                return (fallback != null && fallback > 0) ? fallback : 1;
        }

        private String normalizeDigits(String input) {
                if (input == null)
                        return "";
                StringBuilder sb = new StringBuilder(input.length());
                for (int i = 0; i < input.length(); i++) {
                        char c = input.charAt(i);
                        if (c >= '\u1040' && c <= '\u1049') {
                                sb.append((char) ('0' + (c - '\u1040')));
                        } else {
                                sb.append(c);
                        }
                }
                return sb.toString();
        }
}

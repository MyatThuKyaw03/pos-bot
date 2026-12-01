package com.brlrlr.posbot.bot.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Slf4j
@Component
@SuppressWarnings({ "unchecked", "rawtypes" })
public class RestGeminiGateway implements GeminiGateway {

    private static final String BACKUP_OLLAMA_MODEL = "qwen2.5:3b";

    private static final Pattern ORDER_NUMBER_PATTERN = Pattern.compile("(ORD-\\d{8}-\\d{6})",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern SKU_QTY_PATTERN = Pattern
            .compile("([A-Za-z]{2,15}(?:-[A-Za-z0-9]++)++)\\s++(?:x\\s*|\\*\\s*|qty:?\\s*)?(\\d++)",
                    Pattern.CASE_INSENSITIVE);
    private static final Pattern QTY_SKU_PATTERN = Pattern
            .compile("(\\d++)\\s++(?:x\\s*|\\*\\s*|(?:units?\\s++)?of\\s++)?([A-Za-z]{2,15}(?:-[A-Za-z0-9]++)++)",
                    Pattern.CASE_INSENSITIVE);

    private static final Pattern MULTI_NAME_CLASSIFIER_QTY_PATTERN = Pattern.compile(
            "(.+?)\\s+(\\d+)\\s*(?:ခု|ထုပ်|ဘူး|ပွဲ|လုံး|အိတ်|ကဒ်|ထည်|pcs?|units?|bags?|cups?|boxes?|packs?)",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern ENGLISH_VERB_QTY_NAME_PATTERN = Pattern.compile(
            "(?:buy|order|reserve|want)\\s+(\\d+)\\s+(?:(?:units?|pcs?|bags?|cups?|boxes?|packs?)\\s+)?(?:of\\s+)?(.+)$",
            Pattern.CASE_INSENSITIVE);

    private static final Pattern CATALOG_LINE_PATTERN = Pattern.compile(
            "- SKU: ([^|]+?) \\| Name: ([^|\\n]+?)(?: \\|([^\\n]*))?$",
            Pattern.MULTILINE);

    private final RestClient restClient;
    private final ObjectMapper objectMapper;
    private final String model;
    private final boolean ollamaEnabled;

    public RestGeminiGateway(
            ObjectMapper objectMapper,
            @Value("${app.ollama.enabled:${OLLAMA_ENABLED:true}}") boolean ollamaEnabled,
            @Value("${app.ollama.model:${OLLAMA_MODEL:posbot-ai}}") String model,
            @Value("${app.ollama.base-url:${OLLAMA_BASE_URL:http://localhost:11434}}") String baseUrl) {
        this.objectMapper = objectMapper;
        this.ollamaEnabled = ollamaEnabled;
        this.model = (model == null || model.isBlank()) ? "posbot-ai" : model.trim();

        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(Duration.ofSeconds(5));
        requestFactory.setReadTimeout(Duration.ofSeconds(60));

        this.restClient = RestClient.builder()
                .baseUrl(baseUrl)
                .requestFactory(requestFactory)
                .build();
    }

    @Override
    public GeminiTurnResponse generateTurn(
            String systemInstruction,
            List<Map<String, Object>> contents,
            List<Map<String, Object>> functionDeclarations) {

        if (hasPendingFunctionResponseFromFallback(contents)) {
            return runLocalBilingualToolPlanner(systemInstruction, contents);
        }

        if (ollamaEnabled) {
            try {
                return callLiveOllamaApi(this.model, systemInstruction, contents, functionDeclarations);
            } catch (Exception primaryEx) {
                if (!BACKUP_OLLAMA_MODEL.equalsIgnoreCase(this.model) && isRetriableModelError(primaryEx)) {
                    try {
                        log.info("Primary Ollama model '{}' unavailable ({}), retrying with backup model '{}'",
                                this.model, primaryEx.getMessage(), BACKUP_OLLAMA_MODEL);
                        return callLiveOllamaApi(BACKUP_OLLAMA_MODEL, systemInstruction, contents,
                                functionDeclarations);
                    } catch (Exception backupEx) {
                        log.warn(
                                "Backup Ollama model '{}' also failed ({}), falling back to deterministic bilingual tool dispatcher",
                                BACKUP_OLLAMA_MODEL, backupEx.getMessage());
                    }
                } else {
                    log.warn(
                            "Local Ollama /api/chat call failed ({}), falling back to deterministic bilingual tool dispatcher",
                            primaryEx.getMessage());
                }
            }
        }
        return runLocalBilingualToolPlanner(systemInstruction, contents);
    }

    private boolean isRetriableModelError(Exception ex) {
        String msg = ex.getMessage() != null ? ex.getMessage() : "";
        return msg.contains("404") || msg.contains("model") || msg.contains("not found");
    }

    private boolean hasPendingFunctionResponseFromFallback(List<Map<String, Object>> contents) {
        if (contents == null || contents.size() <= 1) {
            return false;
        }
        Map<String, Object> lastTurn = contents.get(contents.size() - 1);
        List<Map<String, Object>> lastParts = (List<Map<String, Object>>) lastTurn.getOrDefault("parts", List.of());
        boolean lastIsFnResp = !lastParts.isEmpty() && lastParts.get(0).containsKey("functionResponse");
        if (!lastIsFnResp) {
            return false;
        }
        Map<String, Object> prevTurn = contents.get(contents.size() - 2);
        List<Map<String, Object>> prevParts = (List<Map<String, Object>>) prevTurn.getOrDefault("parts", List.of());
        for (Map<String, Object> part : prevParts) {
            if (part.containsKey("thoughtSignature")
                    || part.containsKey("thought_signature")
                    || part.containsKey("thought")) {
                return false;
            }
        }
        return true;
    }

    private GeminiTurnResponse callLiveOllamaApi(
            String targetModel,
            String systemInstruction,
            List<Map<String, Object>> contents,
            List<Map<String, Object>> functionDeclarations) throws Exception {

        String latestUserText = findLatestUserText(contents);
        if (!hasEndingFunctionResponse(contents)) {
            String missingVariantPrompt = checkMissingVariantsForOrderIntent(latestUserText, systemInstruction);
            if (missingVariantPrompt != null) {
                return GeminiTurnResponse.builder()
                        .text(missingVariantPrompt)
                        .fromFallback(false)
                        .build();
            }
        }

        List<Map<String, Object>> ollamaMessages = convertContentsToOllamaMessages(systemInstruction, contents);
        List<Map<String, Object>> ollamaTools = convertFunctionDeclarationsToOllamaTools(functionDeclarations);

        Map<String, Object> requestBody = new LinkedHashMap<String, Object>();
        requestBody.put("model", targetModel);
        requestBody.put("stream", false);
        requestBody.put("keep_alive", "24h");
        requestBody.put("options", Map.of("temperature", 0.1));
        requestBody.put("messages", ollamaMessages);
        if (!ollamaTools.isEmpty()) {
            requestBody.put("tools", ollamaTools);
        }

        log.info("Calling local Ollama /api/chat with model='{}'", targetModel);
        // START TIMER
        long startTime = System.currentTimeMillis();

        String rawResponse = restClient.post()
                .uri("/api/chat")
                .contentType(MediaType.APPLICATION_JSON)
                .body(requestBody)
                .retrieve()
                .body(String.class);

        // END TIMER & LOG SPEED
        long durationMs = System.currentTimeMillis() - startTime;
        log.info("⚡ Ollama generated reply in {} seconds", durationMs / 1000.0);

        JsonNode root = objectMapper.readTree(rawResponse);
        JsonNode messageNode = root.path("message");

        JsonNode toolCallsNode = messageNode.path("tool_calls");
        if (toolCallsNode.isArray() && !toolCallsNode.isEmpty()) {
            JsonNode fnNode = toolCallsNode.get(0).path("function");
            String fnName = fnNode.path("name").asText("");
            JsonNode argsNode = fnNode.get("arguments");

            Map<String, Object> args = Map.of();
            if (argsNode != null && argsNode.isObject()) {
                args = objectMapper.convertValue(argsNode, Map.class);
            } else if (argsNode != null && argsNode.isTextual()) {
                args = objectMapper.readValue(argsNode.asText(), Map.class);
            }

            if (!fnName.isBlank()) {
                Map<String, Object> rawModelContent = Map.of(
                        "role", "model",
                        "parts", List.of(Map.of(
                                "functionCall", Map.of("name", fnName, "args", args),
                                "thoughtSignature", "ollama-local")));
                return GeminiTurnResponse.builder()
                        .functionCall(GeminiFunctionCall.builder().name(fnName).args(args).build())
                        .rawModelContent(rawModelContent)
                        .fromFallback(false)
                        .build();
            }
        }

        String contentText = messageNode.path("content").asText("").trim();
        if (!contentText.isEmpty()) {
            GeminiFunctionCall inlineCall = tryParseInlineToolCallJson(contentText);
            if (inlineCall != null) {
                Map<String, Object> rawModelContent = Map.of(
                        "role", "model",
                        "parts", List.of(Map.of(
                                "functionCall", Map.of("name", inlineCall.getName(), "args", inlineCall.getArgs()),
                                "thoughtSignature", "ollama-local")));
                return GeminiTurnResponse.builder()
                        .functionCall(inlineCall)
                        .rawModelContent(rawModelContent)
                        .fromFallback(false)
                        .build();
            }

            Map<String, Object> rawModelContent = Map.of(
                    "role", "model",
                    "parts", List.of(Map.of("text", contentText, "thoughtSignature", "ollama-local")));
            return GeminiTurnResponse.builder()
                    .text(contentText)
                    .rawModelContent(rawModelContent)
                    .fromFallback(false)
                    .build();
        }

        return runLocalBilingualToolPlanner(systemInstruction, contents);
    }

    private List<Map<String, Object>> convertContentsToOllamaMessages(
            String systemInstruction,
            List<Map<String, Object>> contents) throws Exception {

        List<Map<String, Object>> messages = new ArrayList<Map<String, Object>>();
        if (systemInstruction != null && !systemInstruction.isBlank()) {
            String enhancedSystem = systemInstruction + "\n\n" +
                    "CRITICAL PERSONA RULE: You are a polite female assistant. You MUST always refer to yourself as one of these pronouns \"ညီမ\" or \"မင်မင်\" or \"ကျွန်မ\". You MUST end your sentences with the female polite particles \"ရှင်\" or \"ရှင့်\". NEVER use male pronouns like \"ကျွန်တော်\" or \"ခင်ဗျာ\".\n\n"
                    +
                    "IMPORTANT VARIANT & MULTI-ITEM RULES:\n" +
                    "1. When a buyer orders multiple complete items in one sentence (e.g. 'Shirt Black M 1 ထည် နဲ့ White L 2 ထည် မှာမယ်'), include ALL requested items in the `items` array of `stageOrderItems` as separate entries with their exact leaf variant SKU and quantity.\n"
                    +
                    "2. Step-by-Step Hierarchical Variant Drill-Down:\n"
                    +
                    "   - Case A (No variant specified): If a buyer asks to buy a product that has variants without specifying Level 1 (e.g. 'Shirt မှာမယ်'), DO NOT call `stageOrderItems`. Ask ONLY for Level 1 (e.g. Color), listing in-stock options: e.g. 'Shirt အတွက် ရရှိနိုင်သော Color များမှာ Black, White ဖြစ်ပါတယ်ရှင်။ ဘယ်အရောင်လေး ရွေးမလဲရှင်?'\n"
                    +
                    "   - Case B (Level 1 chosen, Level 2 missing): Once Level 1 is chosen (e.g. 'Black'), filter leaf variants for that color and ask for Level 2 (e.g. Size) and quantity: e.g. 'Black အရောင်မှာရရှိနိုင်သော Size များမှာ S (5 ခု), M (10 ခု) ရှိပါတယ်ရှင်။ ဘယ် Size နဲ့ အရေအတွက် ဘယ်လောက်ယူမလဲရှင်?'\n"
                    +
                    "   - Case C: Once every variant level and quantity is specified, call `stageOrderItems` with the exact leaf variantSku(s).";
            messages.add(Map.of("role", "system", "content", enhancedSystem));
        }

        if (contents == null) {
            return messages;
        }

        for (Map<String, Object> turn : contents) {
            String role = String.valueOf(turn.getOrDefault("role", "user"));
            List<Map<String, Object>> parts = (List<Map<String, Object>>) turn.getOrDefault("parts", List.of());

            for (Map<String, Object> part : parts) {
                if (part.containsKey("text")) {
                    String mappedRole = "model".equalsIgnoreCase(role) ? "assistant" : "user";
                    messages.add(Map.of("role", mappedRole, "content", String.valueOf(part.get("text"))));
                } else if (part.containsKey("functionCall")) {
                    Map<String, Object> fc = (Map<String, Object>) part.get("functionCall");
                    Map<String, Object> toolCall = Map.of(
                            "type", "function",
                            "function", Map.of(
                                    "name", String.valueOf(fc.get("name")),
                                    "arguments", fc.getOrDefault("args", Map.of())));
                    messages.add(Map.of(
                            "role", "assistant",
                            "content", "",
                            "tool_calls", List.of(toolCall)));
                } else if (part.containsKey("functionResponse")) {
                    Map<String, Object> fr = (Map<String, Object>) part.get("functionResponse");
                    Object respObj = fr.getOrDefault("response", Map.of());
                    messages.add(Map.of(
                            "role", "tool",
                            "content", objectMapper.writeValueAsString(respObj)));
                }
            }
        }
        return messages;
    }

    private List<Map<String, Object>> convertFunctionDeclarationsToOllamaTools(
            List<Map<String, Object>> functionDeclarations) {

        if (functionDeclarations == null || functionDeclarations.isEmpty()) {
            return List.of();
        }
        List<Map<String, Object>> tools = new ArrayList<Map<String, Object>>();
        for (Map<String, Object> decl : functionDeclarations) {
            Map<String, Object> fnMap = new LinkedHashMap<String, Object>();
            fnMap.put("name", decl.get("name"));
            fnMap.put("description", decl.getOrDefault("description", ""));
            if (decl.containsKey("parameters")) {
                fnMap.put("parameters", normalizeSchemaTypesToLowercase(decl.get("parameters")));
            }
            tools.add(Map.of("type", "function", "function", fnMap));
        }
        return tools;
    }

    private Object normalizeSchemaTypesToLowercase(Object node) {
        if (node instanceof Map mapNode) {
            Map<String, Object> copy = new LinkedHashMap<String, Object>();
            for (Object entryObj : mapNode.entrySet()) {
                Map.Entry entry = (Map.Entry) entryObj;
                String key = String.valueOf(entry.getKey());
                Object val = entry.getValue();
                if ("type".equals(key) && val instanceof String strVal) {
                    copy.put(key, strVal.toLowerCase(Locale.ROOT));
                } else {
                    copy.put(key, normalizeSchemaTypesToLowercase(val));
                }
            }
            return copy;
        } else if (node instanceof List listNode) {
            List<Object> copyList = new ArrayList<Object>(listNode.size());
            for (Object item : listNode) {
                copyList.add(normalizeSchemaTypesToLowercase(item));
            }
            return copyList;
        }
        return node;
    }

    private GeminiFunctionCall tryParseInlineToolCallJson(String contentText) {
        try {
            String cleaned = contentText
                    .replaceAll("^```(?:json)?\\s*", "")
                    .replaceAll("\\s*```$", "")
                    .trim();
            if (!cleaned.startsWith("{") || !cleaned.endsWith("}")) {
                return null;
            }
            JsonNode node = objectMapper.readTree(cleaned);
            if (node.has("name") && (node.has("arguments") || node.has("args"))) {
                String fnName = node.get("name").asText();
                JsonNode argsNode = node.has("arguments") ? node.get("arguments") : node.get("args");
                Map<String, Object> args = argsNode.isObject()
                        ? objectMapper.convertValue(argsNode, Map.class)
                        : Map.of();
                return GeminiFunctionCall.builder().name(fnName).args(args).build();
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private boolean hasEndingFunctionResponse(List<Map<String, Object>> contents) {
        if (contents == null || contents.isEmpty()) {
            return false;
        }
        Map<String, Object> lastTurn = contents.get(contents.size() - 1);
        List<Map<String, Object>> parts = (List<Map<String, Object>>) lastTurn.getOrDefault("parts", List.of());
        return !parts.isEmpty() && parts.get(0).containsKey("functionResponse");
    }

    private GeminiTurnResponse runLocalBilingualToolPlanner(
            String systemInstruction,
            List<Map<String, Object>> contents) {
        if (contents.isEmpty()) {
            return GeminiTurnResponse.builder()
                    .text("မင်္ဂလာပါရှင့်! ဘာများကူညီပေးရမလဲရှင်။ / Hello! How can I help you today?")
                    .fromFallback(true)
                    .build();
        }

        Map<String, Object> lastTurn = contents.get(contents.size() - 1);
        List<Map<String, Object>> parts = (List<Map<String, Object>>) lastTurn.getOrDefault("parts", List.of());

        if (!parts.isEmpty() && parts.get(0).containsKey("functionResponse")) {
            Map<String, Object> fnResp = (Map<String, Object>) parts.get(0).get("functionResponse");
            String fnName = String.valueOf(fnResp.get("name"));
            Map<String, Object> responseData = (Map<String, Object>) fnResp.get("response");
            String userText = findLatestUserText(contents);
            boolean burmese = containsMyanmarScript(userText);
            return GeminiTurnResponse.builder()
                    .text(formatToolResponseText(fnName, responseData, burmese))
                    .fromFallback(true)
                    .build();
        }

        String userText = findLatestUserText(contents);
        Matcher orderStatusMatcher = ORDER_NUMBER_PATTERN.matcher(userText);
        if (orderStatusMatcher.find()) {
            return GeminiTurnResponse.builder()
                    .functionCall(GeminiFunctionCall.builder()
                            .name(BotToolService.TOOL_CHECK_ORDER_STATUS)
                            .args(Map.of("orderNumber", orderStatusMatcher.group(1).toUpperCase(Locale.ROOT)))
                            .build())
                    .fromFallback(true)
                    .build();
        }

        String missingVariantPrompt = checkMissingVariantsForOrderIntent(userText, systemInstruction);
        if (missingVariantPrompt != null) {
            return GeminiTurnResponse.builder()
                    .text(missingVariantPrompt)
                    .fromFallback(true)
                    .build();
        }

        List<Map<String, Object>> orderItems = extractOrderItems(userText, systemInstruction);
        if (!orderItems.isEmpty()) {
            return GeminiTurnResponse.builder()
                    .functionCall(GeminiFunctionCall.builder()
                            .name(BotToolService.TOOL_STAGE_ORDER_ITEMS)
                            .args(Map.of("items", orderItems))
                            .build())
                    .fromFallback(true)
                    .build();
        }

        String keyword = extractSearchKeyword(userText);
        return GeminiTurnResponse.builder()
                .functionCall(GeminiFunctionCall.builder()
                        .name(BotToolService.TOOL_SEARCH_PRODUCT_STOCK)
                        .args(Map.of("keyword", keyword))
                        .build())
                .fromFallback(true)
                .build();
    }

    private String checkMissingVariantsForOrderIntent(String rawText, String systemInstruction) {
        if (rawText == null || rawText.isBlank() || systemInstruction == null || systemInstruction.isBlank()) {
            return null;
        }

        boolean burmese = containsMyanmarScript(rawText);
        String lowerBuyerText = rawText.toLowerCase(Locale.ROOT);

        Matcher cm = CATALOG_LINE_PATTERN.matcher(systemInstruction);
        Map<String, String> skuToLineRest = new HashMap<String, String>();
        Map<String, String> skuToName = new HashMap<String, String>();
        while (cm.find()) {
            String sku = cm.group(1).trim();
            String name = cm.group(2).trim();
            String rest = cm.group(3) != null ? cm.group(3) : "";
            skuToLineRest.put(sku.toUpperCase(Locale.ROOT), rest);
            skuToName.put(sku.toUpperCase(Locale.ROOT), name);
        }

        List<Map<String, Object>> extracted = extractOrderItems(rawText, systemInstruction);
        List<String> targetSkus = new ArrayList<String>();
        for (Map<String, Object> item : extracted) {
            targetSkus.add(String.valueOf(item.get("sku")).toUpperCase(Locale.ROOT));
        }

        if (targetSkus.isEmpty()) {
            boolean orderIntent = lowerBuyerText.contains("buy") || lowerBuyerText.contains("order")
                    || lowerBuyerText.contains("reserve") || lowerBuyerText.contains("want")
                    || rawText.contains("မှာ") || rawText.contains("ဝယ်") || rawText.contains("ယူမယ်")
                    || rawText.contains("လိုချင်") || rawText.contains("ပေးပါ");
            if (orderIntent) {
                for (Map.Entry<String, String> entry : skuToName.entrySet()) {
                    String sku = entry.getKey();
                    String name = entry.getValue().toLowerCase(Locale.ROOT);
                    if (lowerBuyerText.contains(name) || lowerBuyerText.contains(sku.toLowerCase(Locale.ROOT))) {
                        targetSkus.add(sku);
                        break;
                    }
                }
            }
        }

        for (String sku : targetSkus) {
            String rest = skuToLineRest.getOrDefault(sku, "");
            String prodName = skuToName.getOrDefault(sku, sku);

            // 1. Check Leaf Variants format: Leaf Variants: Variant SKU: ...
            if (rest.contains("Leaf Variants: Variant SKU:")) {
                int leafStart = rest.indexOf("Leaf Variants: Variant SKU:");
                String leafSegment = rest.substring(leafStart + "Leaf Variants: Variant SKU:".length());
                int barIdx = leafSegment.indexOf('|');
                if (barIdx > 0) {
                    leafSegment = leafSegment.substring(0, barIdx);
                }

                // Parse leaf variants: e.g. SHIRT-BLACK-S [Color=Black, Size=S, avail=5]
                Matcher leafMatcher = Pattern.compile("([A-Za-z0-9\\-_]+)\\s*\\[(.*?)(?:,\\s*avail=(\\d+))\\]")
                        .matcher(leafSegment);
                List<String> availableL1 = new ArrayList<String>();
                Map<String, List<String>> l1ToL2 = new LinkedHashMap<String, List<String>>();

                while (leafMatcher.find()) {
                    String attrs = leafMatcher.group(2);
                    int avail = leafMatcher.group(3) != null ? Integer.parseInt(leafMatcher.group(3)) : 0;
                    if (avail <= 0) continue;

                    String color = null;
                    String size = null;
                    for (String part : attrs.split(",")) {
                        String[] kv = part.trim().split("=");
                        if (kv.length == 2) {
                            if ("Color".equalsIgnoreCase(kv[0].trim())) color = kv[1].trim();
                            if ("Size".equalsIgnoreCase(kv[0].trim())) size = kv[1].trim();
                        }
                    }
                    if (color != null) {
                        if (!availableL1.contains(color)) {
                            availableL1.add(color);
                        }
                        if (size != null) {
                            l1ToL2.computeIfAbsent(color.toLowerCase(Locale.ROOT), k -> new ArrayList<String>())
                                    .add(String.format("%s (%d %s)", size, avail, burmese ? "ခု" : "units"));
                        }
                    }
                }

                // Case A: Level 1 not chosen
                String matchedL1 = null;
                for (String c : availableL1) {
                    Pattern p = Pattern.compile("(?i)(?:^|[^a-zA-Z0-9])" + Pattern.quote(c) + "(?:$|[^a-zA-Z0-9])");
                    String lowerC = c.toLowerCase(Locale.ROOT);
                    boolean matchesToken = p.matcher(lowerBuyerText).find();
                    boolean matchesSubstring = (lowerC.length() > 2 || !lowerC.matches("^[a-zA-Z0-9]+$")) && lowerBuyerText.contains(lowerC);
                    if (matchesToken || matchesSubstring) {
                        matchedL1 = c;
                        break;
                    }
                }

                if (matchedL1 == null && !availableL1.isEmpty()) {
                    return burmese
                            ? String.format("%s အတွက် ရရှိနိုင်သော Color များမှာ %s ဖြစ်ပါတယ်ရှင်။ ဘယ်အရောင်လေး ရွေးမလဲရှင်?",
                                    prodName, String.join(", ", availableL1))
                            : String.format("Available Color options for %s are %s. Which color would you like?",
                                    prodName, String.join(", ", availableL1));
                }

                // Case B: Level 1 chosen, Level 2 missing
                if (matchedL1 != null) {
                    List<String> l2List = l1ToL2.getOrDefault(matchedL1.toLowerCase(Locale.ROOT), List.of());
                    boolean matchedL2 = false;
                    for (String optStr : l2List) {
                        String sName = optStr.split("\\s+")[0];
                        Pattern p = Pattern.compile("(?i)(?:^|[^a-zA-Z0-9])" + Pattern.quote(sName) + "(?:$|[^a-zA-Z0-9])");
                        String lowerS = sName.toLowerCase(Locale.ROOT);
                        boolean matchesToken = p.matcher(lowerBuyerText).find();
                        boolean matchesSubstring = (lowerS.length() > 2 || !lowerS.matches("^[a-zA-Z0-9]+$")) && lowerBuyerText.contains(lowerS);
                        if (matchesToken || matchesSubstring) {
                            matchedL2 = true;
                            break;
                        }
                    }
                    if (!matchedL2 && !l2List.isEmpty()) {
                        return burmese
                                ? String.format("%s အရောင်မှာရရှိနိုင်သော Size များမှာ %s ရှိပါတယ်ရှင်။ ဘယ် Size နဲ့ အရေအတွက် ဘယ်လောက်ယူမလဲရှင်?",
                                        matchedL1, String.join(", ", l2List))
                                : String.format("Available Size options for %s are %s. Which size and quantity would you like?",
                                        matchedL1, String.join(", ", l2List));
                    }
                }
            }

            // 2. Check JSON Variants format: Variants: {...}
            if (rest.contains("Variants:") && rest.contains("{")) {
                int braceStart = rest.indexOf('{');
                int braceEnd = rest.lastIndexOf('}');
                if (braceStart >= 0 && braceEnd > braceStart) {
                    String jsonPart = rest.substring(braceStart, braceEnd + 1);
                    try {
                        Map<String, Object> attrMap = objectMapper.readValue(jsonPart, Map.class);
                        List<String> missingDescriptions = new ArrayList<String>();
                        for (Map.Entry<String, Object> entry : attrMap.entrySet()) {
                            String attrKey = entry.getKey();
                            String rawVal = String.valueOf(entry.getValue()).trim();
                            if (rawVal.isEmpty()) continue;

                            String[] options = rawVal.split("[,/|]");
                            boolean matchedAny = false;
                            for (String opt : options) {
                                String trimmedOpt = opt.trim().toLowerCase(Locale.ROOT);
                                if (!trimmedOpt.isEmpty() && lowerBuyerText.contains(trimmedOpt)) {
                                    matchedAny = true;
                                    break;
                                }
                            }
                            if (!matchedAny) {
                                missingDescriptions.add(attrKey + " (" + rawVal + ")");
                            }
                        }
                        if (!missingDescriptions.isEmpty()) {
                            if (burmese) {
                                return String.format(
                                        "%s အတွက် ရရှိနိုင်သော အမျိုးအစားများမှာ %s ဖြစ်ပါတယ်ရှင်။ ဘယ် အမျိုးအစား ရွေးမလဲရှင်?",
                                        prodName, String.join(", ", missingDescriptions));
                            }
                            return String.format(
                                    "For %s, available options are: %s. Which would you like?",
                                    prodName, String.join(", ", missingDescriptions));
                        }
                    } catch (Exception ignored) {
                    }
                }
            }
        }
        return null;
    }

    private List<Map<String, Object>> extractOrderItems(String rawText, String systemInstruction) {
        String text = normalizeMyanmarDigits(rawText).trim();
        List<Map<String, Object>> items = new ArrayList<Map<String, Object>>();
        String lower = text.toLowerCase(Locale.ROOT);
        boolean orderIntent = lower.contains("buy") || lower.contains("order") || lower.contains("reserve")
                || lower.contains("want")
                || text.contains("ဝယ်") || text.contains("မှာ") || text.contains("ယူမယ်")
                || text.contains("လိုချင်") || text.contains("ပေးပါ");

        Matcher m3 = MULTI_NAME_CLASSIFIER_QTY_PATTERN.matcher(text);
        while (m3.find()) {
            String candidateProduct = m3.group(1).trim();
            int qty = Integer.parseInt(m3.group(2));
            String resolvedSku = resolveSkuFromCatalogOrName(candidateProduct, systemInstruction);
            if (resolvedSku != null && !resolvedSku.isBlank() && qty > 0) {
                items.add(Map.of("sku", resolvedSku, "quantity", qty));
            }
        }

        if (items.isEmpty()) {
            Matcher m1 = SKU_QTY_PATTERN.matcher(text);
            while (m1.find()) {
                items.add(Map.of(
                        "sku", m1.group(1).toUpperCase(Locale.ROOT),
                        "quantity", Integer.parseInt(m1.group(2))));
            }
        }

        if (items.isEmpty() && orderIntent) {
            Matcher m2 = QTY_SKU_PATTERN.matcher(text);
            while (m2.find()) {
                items.add(Map.of(
                        "sku", m2.group(2).toUpperCase(Locale.ROOT),
                        "quantity", Integer.parseInt(m2.group(1))));
            }
        }

        if (items.isEmpty() && orderIntent) {
            Matcher m4 = ENGLISH_VERB_QTY_NAME_PATTERN.matcher(text);
            if (m4.find()) {
                int qty = Integer.parseInt(m4.group(1));
                String candidateProduct = m4.group(2).trim();
                String resolvedSku = resolveSkuFromCatalogOrName(candidateProduct, systemInstruction);
                if (resolvedSku != null && !resolvedSku.isBlank() && qty > 0) {
                    items.add(Map.of("sku", resolvedSku, "quantity", qty));
                }
            }
        }

        return items;
    }

    private String resolveSkuFromCatalogOrName(String candidateProduct, String systemInstruction) {
        if (candidateProduct == null || candidateProduct.isBlank()) {
            return null;
        }
        String cleanedCandidate = candidateProduct
                .replaceAll("^(?i)(please|i want to|i would like to|can i|buy|order|reserve|and|with|နဲ့|နှင့်)\\s+",
                        "")
                .trim();

        if (systemInstruction != null && !systemInstruction.isBlank()) {
            Matcher cm = CATALOG_LINE_PATTERN.matcher(systemInstruction);
            String lowerCandidate = cleanedCandidate.toLowerCase(Locale.ROOT);
            Set<String> candidateTokens = tokenizeWords(lowerCandidate);

            String bestTokenMatchSku = null;
            int bestTokenOverlap = 0;

            while (cm.find()) {
                String sku = cm.group(1).trim();
                String name = cm.group(2).trim();
                String lowerName = name.toLowerCase(Locale.ROOT);

                if (lowerName.equals(lowerCandidate)
                        || lowerName.contains(lowerCandidate)
                        || lowerCandidate.contains(lowerName)
                        || sku.equalsIgnoreCase(cleanedCandidate)) {
                    return sku;
                }

                Set<String> catalogTokens = tokenizeWords(lowerName + " " + sku.toLowerCase(Locale.ROOT));
                int overlap = 0;
                for (String token : candidateTokens) {
                    if (catalogTokens.contains(token)) {
                        overlap++;
                    }
                }
                if (overlap > bestTokenOverlap) {
                    bestTokenOverlap = overlap;
                    bestTokenMatchSku = sku;
                }
            }

            if (bestTokenMatchSku != null && bestTokenOverlap >= 1) {
                return bestTokenMatchSku;
            }
        }
        return cleanedCandidate;
    }

    private Set<String> tokenizeWords(String input) {
        Set<String> tokens = new HashSet<String>();
        if (input == null)
            return tokens;
        for (String part : input.split("[\\s\\-_(),.:;|]+")) {
            String trimmed = part.trim();
            if (!trimmed.isEmpty()) {
                tokens.add(trimmed);
            }
        }
        return tokens;
    }

    private String normalizeMyanmarDigits(String input) {
        if (input == null) {
            return "";
        }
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

    private String extractSearchKeyword(String text) {
        Matcher skuMatcher = Pattern.compile("([A-Za-z]{2,15}(?:-[A-Za-z0-9]++)++)").matcher(text);
        if (skuMatcher.find()) {
            return skuMatcher.group(1).toUpperCase(Locale.ROOT);
        }
        String cleaned = text.replaceAll(
                "(?i)(stock|available|price|how much|do you have|show|list|all|products|catalog|လက်ကျန်|ဈေး|ရှိလား|ပြပါ)",
                "").trim();
        return cleaned.length() > 30 ? "" : cleaned;
    }

    private String formatToolResponseText(String fnName, Map<String, Object> responseData, boolean burmese) {
        boolean success = Boolean.TRUE.equals(responseData.get("success"));
        if (!success) {
            String err = String.valueOf(responseData.getOrDefault("error", "Unknown error"));
            return burmese
                    ? "တောင်းပန်ပါတယ်ရှင့် - " + err
                    : "Sorry, your request could not be completed: " + err;
        }

        if (responseData.containsKey("message") && responseData.get("message") != null) {
            return String.valueOf(responseData.get("message"));
        }

        if (BotToolService.TOOL_SEARCH_PRODUCT_STOCK.equals(fnName)) {
            List<Map<String, Object>> products = objectMapper.convertValue(
                    responseData.get("products"),
                    List.class);
            if (products == null || products.isEmpty()) {
                return burmese
                        ? "ပစ္စည်းလေး ကုန်နေပါသေးတယ်ရှင့်"
                        : "We are sorry. That product is now out of stock.";
            }
            StringBuilder sb = new StringBuilder();
            sb.append(burmese ? "ဆိုင်မှာရနိုင်သော စာရင်းလေးပါရှင့် -\n" : "Available products in stock:\n");
            for (Map<String, Object> p : products) {
                String name = String.valueOf(p.getOrDefault("name", ""));
                String sku = String.valueOf(p.getOrDefault("sku", ""));
                String price = formatPriceString(p.get("price"));
                String currency = String.valueOf(p.getOrDefault("currency", "MMK"));
                Object availVal = p.get("available_stock") != null ? p.get("available_stock") : p.get("availableStock");
                int avail = availVal instanceof Number num ? num.intValue() : 0;

                if (burmese) {
                    sb.append(String.format("- %s (%s): %s %s | လက်ကျန် (available_stock): %d ခု\n",
                            name, sku, price, currency, avail));
                } else {
                    sb.append(String.format("- %s (%s): %s %s | available_stock: %d\n",
                            name, sku, price, currency, avail));
                }
            }
            return sb.toString().trim();
        }

        if (BotToolService.TOOL_PLACE_CUSTOMER_ORDER.equals(fnName)) {
            Map<String, Object> order = objectMapper.convertValue(responseData.get("order"), Map.class);
            String orderNumber = String.valueOf(order.getOrDefault("orderNumber", order.getOrDefault("order_number", "")));
            String totalAmount = formatPriceString(order.get("totalAmount") != null ? order.get("totalAmount") : order.get("total_amount"));
            String currency = String.valueOf(order.getOrDefault("currency", "MMK"));
            String status = String.valueOf(order.getOrDefault("status", ""));
            String expiresAt = String.valueOf(order.getOrDefault("expiresAt", order.getOrDefault("expires_at", "")));

            if (burmese) {
                return String.format(
                        "အော်ဒါအမှတ် %s ဖြင့် စာရင်းသွင်းပြီး ၁၅ မိနစ်စာ Stock ဖယ်ထားပေးပါတယ်ရှင့်။ စုစုပေါင်းကျသင့်ငွေ %s %s ဖြစ်ပါတယ်ရှင့် (Status: %s, သက်တမ်းကုန်ဆုံးချိန်: %s)။",
                        orderNumber, totalAmount, currency, status, expiresAt);
            }
            return String.format(
                    "Order %s has been reserved for 15 minutes! Total amount: %s %s (Status: %s, Expires at: %s).",
                    orderNumber, totalAmount, currency, status, expiresAt);
        }

        if (BotToolService.TOOL_CHECK_ORDER_STATUS.equals(fnName)) {
            Map<String, Object> order = objectMapper.convertValue(responseData.get("order"), Map.class);
            String orderNumber = String.valueOf(order.getOrDefault("orderNumber", order.getOrDefault("order_number", "")));
            String status = String.valueOf(order.getOrDefault("status", ""));
            String totalAmount = formatPriceString(order.get("totalAmount") != null ? order.get("totalAmount") : order.get("total_amount"));
            String currency = String.valueOf(order.getOrDefault("currency", "MMK"));

            if (burmese) {
                return String.format(
                        "အော်ဒါအမှတ် %s ၏ လက်ရှိအခြေအနေမှာ %s ဖြစ်ပါသည် (စုစုပေါင်း: %s %s)။",
                        orderNumber, status, totalAmount, currency);
            }
            return String.format(
                    "Order %s status is currently %s (Total: %s %s).",
                    orderNumber, status, totalAmount, currency);
        }

        return "Done.";
    }

    private String formatPriceString(Object val) {
        if (val == null)
            return "0";
        if (val instanceof BigDecimal bd)
            return bd.toPlainString();
        try {
            return new BigDecimal(String.valueOf(val)).toPlainString();
        } catch (Exception e) {
            return String.valueOf(val);
        }
    }

    private String findLatestUserText(List<Map<String, Object>> contents) {
        for (int i = contents.size() - 1; i >= 0; i--) {
            Map<String, Object> turn = contents.get(i);
            if ("user".equals(turn.get("role"))) {
                List<Map<String, Object>> parts = (List<Map<String, Object>>) turn.getOrDefault("parts", List.of());
                for (Map<String, Object> part : parts) {
                    if (part.containsKey("text")) {
                        return String.valueOf(part.get("text"));
                    }
                }
            }
        }
        return "";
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
}
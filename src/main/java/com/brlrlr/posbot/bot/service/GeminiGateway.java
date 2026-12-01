package com.brlrlr.posbot.bot.service;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;
import java.util.Map;

public interface GeminiGateway {

    GeminiTurnResponse generateTurn(
            String systemInstruction,
            List<Map<String, Object>> contents,
            List<Map<String, Object>> functionDeclarations
    );

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    class GeminiTurnResponse {
        private String text;
        private GeminiFunctionCall functionCall;
        private Map<String, Object> rawModelContent;
        private boolean fromFallback;

        public boolean hasFunctionCall() {
            return functionCall != null && functionCall.getName() != null;
        }
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    class GeminiFunctionCall {
        private String name;
        private Map<String, Object> args;
    }
}

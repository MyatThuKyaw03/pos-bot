package com.brlrlr.posbot.bot.dto;

import com.brlrlr.posbot.order.dto.OrderItemResponse;
import com.brlrlr.posbot.order.dto.OrderResponse;
import com.brlrlr.posbot.order.entity.OrderStatus;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class OrderPlacementToolResult {

    private UUID orderId;

    @JsonProperty("order_number")
    private String orderNumber;

    private OrderStatus status;

    @JsonProperty("total_amount")
    private BigDecimal totalAmount;

    private String currency;

    @JsonProperty("customer_name")
    private String customerName;

    @JsonProperty("customer_phone")
    private String customerPhone;

    @JsonProperty("customer_address")
    private String customerAddress;

    @JsonProperty("expires_at")
    private OffsetDateTime expiresAt;

    private List<OrderItemResponse> items;

    public static OrderPlacementToolResult fromOrderResponse(OrderResponse order) {
        return OrderPlacementToolResult.builder()
                .orderId(order.getId())
                .orderNumber(order.getOrderNumber())
                .status(order.getStatus())
                .totalAmount(order.getTotalAmount())
                .currency(order.getCurrency())
                .customerName(order.getCustomerName())
                .customerPhone(order.getCustomerPhone())
                .customerAddress(order.getCustomerAddress())
                .expiresAt(order.getExpiresAt())
                .items(order.getItems())
                .build();
    }
}


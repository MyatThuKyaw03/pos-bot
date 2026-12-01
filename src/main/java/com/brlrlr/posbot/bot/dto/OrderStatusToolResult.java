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

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class OrderStatusToolResult {

    @JsonProperty("order_number")
    private String orderNumber;

    private OrderStatus status;

    @JsonProperty("total_amount")
    private BigDecimal totalAmount;

    private String currency;

    @JsonProperty("expires_at")
    private OffsetDateTime expiresAt;

    private String customerName;

    private String customerPhone;

    private String customerAddress;

    private List<OrderItemResponse> items;

    public static OrderStatusToolResult fromOrderResponse(OrderResponse order) {
        return OrderStatusToolResult.builder()
                .orderNumber(order.getOrderNumber())
                .status(order.getStatus())
                .totalAmount(order.getTotalAmount())
                .currency(order.getCurrency())
                .expiresAt(order.getExpiresAt())
                .customerName(order.getCustomerName())
                .customerPhone(order.getCustomerPhone())
                .customerAddress(order.getCustomerAddress())
                .items(order.getItems())
                .build();
    }
}


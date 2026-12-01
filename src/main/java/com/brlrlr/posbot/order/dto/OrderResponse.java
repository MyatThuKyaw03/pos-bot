package com.brlrlr.posbot.order.dto;

import com.brlrlr.posbot.order.entity.Order;
import com.brlrlr.posbot.order.entity.OrderStatus;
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
public class OrderResponse {

    private UUID id;
    private UUID tenantId;
    private String orderNumber;
    private String customerChatId;
    private String customerName;
    private String customerPhone;
    private String customerAddress;
    private String slipImagePath;
    private BigDecimal totalAmount;
    private String currency;
    private OrderStatus status;
    private OffsetDateTime expiresAt;
    private Long version;
    private OffsetDateTime createdAt;
    private List<OrderItemResponse> items;

    public static OrderResponse fromEntity(Order order, String currency) {
        List<OrderItemResponse> itemResponses = order.getItems() == null
                ? List.of()
                : order.getItems().stream().map(OrderItemResponse::fromEntity).toList();

        return OrderResponse.builder()
                .id(order.getId())
                .tenantId(order.getTenantId())
                .orderNumber(order.getOrderNumber())
                .customerChatId(order.getCustomerChatId())
                .customerName(order.getCustomerName())
                .customerPhone(order.getCustomerPhone())
                .customerAddress(order.getCustomerAddress())
                .slipImagePath(order.getSlipImagePath())
                .totalAmount(order.getTotalAmount())
                .currency(currency != null ? currency : "MMK")
                .status(order.getStatus())
                .expiresAt(order.getExpiresAt())
                .version(order.getVersion())
                .createdAt(order.getCreatedAt())
                .items(itemResponses)
                .build();
    }
}


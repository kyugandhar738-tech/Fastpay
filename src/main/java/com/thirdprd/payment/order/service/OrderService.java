package com.thirdprd.payment.order.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.thirdprd.payment.common.enums.ErrorCode;
import com.thirdprd.payment.common.enums.OrderStatus;
import com.thirdprd.payment.common.exception.BusinessException;
import com.thirdprd.payment.common.exception.ResourceNotFoundException;
import com.thirdprd.payment.order.dto.CreateOrderRequest;
import com.thirdprd.payment.order.dto.OrderResponse;
import com.thirdprd.payment.order.entity.Order;
import com.thirdprd.payment.order.repository.OrderRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Service
public class OrderService {

    public static final Set<String> SUPPORTED_CURRENCIES = Set.of("INR");

    private final OrderRepository orderRepository;
    private final ObjectMapper objectMapper;

    public OrderService(OrderRepository orderRepository, ObjectMapper objectMapper) {
        this.orderRepository = orderRepository;
        this.objectMapper = objectMapper;
    }

    @Transactional
    public OrderResponse createOrder(UUID merchantId, CreateOrderRequest request) {
        if (request.getAmount() == null || request.getAmount() < 100) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "Minimum order amount is 100 minor units");
        }

        String currency = (request.getCurrency() != null && !request.getCurrency().isBlank())
                ? request.getCurrency().trim().toUpperCase()
                : "INR";
        if (!SUPPORTED_CURRENCIES.contains(currency)) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "Unsupported currency: " + currency);
        }
        if (request.getReceipt() != null && request.getReceipt().length() > 100) {
            throw new BusinessException(ErrorCode.BAD_REQUEST, "Receipt must not exceed 100 characters");
        }

        Instant expiresAt = request.getExpiresAt() != null
                ? request.getExpiresAt()
                : Instant.now().plus(30, ChronoUnit.MINUTES);

        String notesJson = null;
        if (request.getNotes() != null && !request.getNotes().isEmpty()) {
            try {
                notesJson = objectMapper.writeValueAsString(request.getNotes());
            } catch (JsonProcessingException e) {
                notesJson = "{}";
            }
        }

        Order order = Order.builder()
                .merchantId(merchantId)
                .customerId(request.getCustomerId())
                .amount(request.getAmount())
                .currency(currency)
                .status(OrderStatus.CREATED)
                .receipt(request.getReceipt())
                .notes(notesJson)
                .expiresAt(expiresAt)
                .build();

        Order savedOrder = orderRepository.save(order);
        return mapToResponse(savedOrder);
    }

    @Transactional(readOnly = true)
    public OrderResponse getOrder(UUID merchantId, UUID orderId) {
        Order order = orderRepository.findByIdAndMerchantId(orderId, merchantId)
                .orElseThrow(() -> new ResourceNotFoundException("Order", orderId));
        return mapToResponse(order);
    }

    @Transactional(readOnly = true)
    public java.util.List<OrderResponse> getOrdersForMerchant(UUID merchantId) {
        return orderRepository.findByMerchantIdOrderByCreatedAtDesc(merchantId).stream()
                .map(this::mapToResponse)
                .toList();
    }

    public Order getOrderEntity(UUID merchantId, UUID orderId) {
        return orderRepository.findByIdAndMerchantId(orderId, merchantId)
                .orElseThrow(() -> new ResourceNotFoundException("Order", orderId));
    }

    public Order getOrderEntityForUpdate(UUID merchantId, UUID orderId) {
        return orderRepository.findByIdAndMerchantIdForUpdate(orderId, merchantId)
                .orElseThrow(() -> new ResourceNotFoundException("Order", orderId));
    }

    public OrderResponse mapToResponse(Order order) {
        Map<String, Object> notesMap = null;
        if (order.getNotes() != null && !order.getNotes().isBlank()) {
            try {
                notesMap = objectMapper.readValue(order.getNotes(), new TypeReference<Map<String, Object>>() {});
            } catch (Exception ignored) {
            }
        }

        return OrderResponse.builder()
                .id(order.getId())
                .merchantId(order.getMerchantId())
                .customerId(order.getCustomerId())
                .amount(order.getAmount())
                .currency(order.getCurrency())
                .status(order.getStatus())
                .receipt(order.getReceipt())
                .notes(notesMap)
                .expiresAt(order.getExpiresAt())
                .createdAt(order.getCreatedAt())
                .build();
    }
}

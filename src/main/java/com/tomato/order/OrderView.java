package com.tomato.order;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record OrderView(
        UUID id,
        String status,
        @JsonProperty("payment_status") String paymentStatus,
        BigDecimal total,
        @JsonProperty("customer_id") UUID customerId,
        @JsonProperty("restaurant_id") UUID restaurantId,
        @JsonProperty("rider_id") UUID riderId,
        @JsonProperty("drop_lat") double dropLat,
        @JsonProperty("drop_lng") double dropLng,
        @JsonProperty("created_at") Instant createdAt) {}

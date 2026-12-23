package com.tomato.order;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/orders")
public class OrderController {
    record StatusRequest(@NotNull OrderStatus status) {}

    private final OrderService orders;

    OrderController(OrderService orders) {
        this.orders = orders;
    }

    @PostMapping
    ResponseEntity<OrderView> create(@AuthenticationPrincipal Jwt jwt,
                                     @RequestHeader(value = "Idempotency-Key", required = false) String key,
                                     @Valid @RequestBody CreateOrder body) {
        if (!"CUSTOMER".equals(jwt.getClaimAsString("role"))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Only customers can place orders");
        }
        if (key == null || key.isBlank() || key.length() > 200) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Idempotency-Key header is required (max 200 chars)");
        }
        var result = orders.create(UUID.fromString(jwt.getSubject()), key, body);
        return ResponseEntity.status(result.created() ? HttpStatus.CREATED : HttpStatus.OK).body(result.order());
    }

    @GetMapping("/{id}")
    OrderView get(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
        return orders.getFor(id, UUID.fromString(jwt.getSubject()), jwt.getClaimAsString("role"));
    }

    @PostMapping("/{id}/status")
    OrderView status(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id,
                     @Valid @RequestBody StatusRequest body) {
        return orders.changeStatus(id, UUID.fromString(jwt.getSubject()), jwt.getClaimAsString("role"), body.status());
    }
}

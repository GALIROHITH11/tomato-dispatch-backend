package com.tomato.order;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

@JsonIgnoreProperties(ignoreUnknown = true)
public record CreateOrder(
        @NotNull @JsonProperty("restaurant_id") @JsonAlias("restaurantId") UUID restaurantId,
        List<@Valid Item> items,
        @DecimalMin("0.01") BigDecimal total,
        @NotNull @Valid @JsonProperty("delivery_location")
        @JsonAlias({"drop", "delivery", "location", "dropoff"}) Point deliveryLocation) {

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Item(
            @NotBlank String name,
            @Min(1) @JsonAlias("qty") int quantity,
            @NotNull @DecimalMin("0.00") BigDecimal price) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Point(
            @NotNull @JsonAlias("latitude") Double lat,
            @NotNull @JsonAlias({"lon", "longitude"}) Double lng) {}
}

package com.tomato.eval;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.tomato.auth.TokenService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@ConditionalOnProperty(name = "app.eval-enabled", havingValue = "true")
public class EvalController {
    record Point(@NotNull Double lat, @NotNull Double lng) {}
    record Request(@Min(0) @Max(500) int riders,
                   @Min(0) @Max(500) int restaurants,
                   @Min(0) @Max(500) int customers,
                   @NotNull @Valid Point near,
                   @JsonProperty("rider_capacity") @Min(1) @Max(10) Integer riderCapacity) {}
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Actor(UUID id, String token, Integer capacity) {}
    record Response(List<Actor> riders, List<Actor> restaurants, List<Actor> customers) {}

    private final JdbcTemplate db;
    private final TokenService tokens;

    EvalController(JdbcTemplate db, TokenService tokens) {
        this.db = db;
        this.tokens = tokens;
    }

    @PostMapping("/api/eval/actors")
    @Transactional
    Response create(@Valid @RequestBody Request r) {
        int capacity = r.riderCapacity() == null ? 2 : r.riderCapacity();
        return new Response(
            make(r.riders(), "RIDER", r.near(), capacity),
            make(r.restaurants(), "RESTAURANT", r.near(), null),
            make(r.customers(), "CUSTOMER", r.near(), null));
    }

    private List<Actor> make(int count, String role, Point near, Integer capacity) {
        var list = new ArrayList<Actor>(count);
        var random = ThreadLocalRandom.current();
        for (int i = 0; i < count; i++) {
            UUID id = UUID.randomUUID();
            db.update("INSERT INTO users(id, role, lat, lng) VALUES (?,?,?,?)", id, role,
                near.lat() + random.nextDouble(-0.01, 0.01),
                near.lng() + random.nextDouble(-0.01, 0.01));
            if (capacity != null) {
                db.update("INSERT INTO riders(user_id, capacity) VALUES (?,?)", id, capacity);
            }
            list.add(new Actor(id, tokens.issue(id, role), capacity));
        }
        return list;
    }
}

package com.tomato.order;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.OffsetDateTime;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

@Service
public class OrderService {
    public record Result(OrderView order, boolean created) {}

    private record Locked(UUID customerId, UUID restaurantId, UUID riderId,
                          OrderStatus status, String paymentStatus) {}

    private static final RowMapper<OrderView> VIEW = (rs, n) -> new OrderView(
            rs.getObject("id", UUID.class), rs.getString("status"), rs.getString("payment_status"),
            rs.getBigDecimal("total"), rs.getObject("customer_id", UUID.class),
            rs.getObject("restaurant_id", UUID.class), rs.getObject("rider_id", UUID.class),
            rs.getDouble("drop_lat"), rs.getDouble("drop_lng"),
            rs.getObject("created_at", OffsetDateTime.class).toInstant());

    private final JdbcTemplate db;
    private final TransactionTemplate tx;

    OrderService(JdbcTemplate db, PlatformTransactionManager tm) {
        this.db = db;
        this.tx = new TransactionTemplate(tm);
    }

    // ---------- create (idempotent) ----------

    public Result create(UUID customerId, String key, CreateOrder req) {
        String hash = sha256(req.toString());
        try {
            return tx.execute(s -> insert(customerId, key, hash, req));
        } catch (DuplicateKeyException race) {
            // Two requests with the same key arrived together; the loser returns the winner's order.
            return replay(customerId, key, hash).orElseThrow(() -> race);
        }
    }

    private Result insert(UUID customerId, String key, String hash, CreateOrder req) {
        var prior = replay(customerId, key, hash);
        if (prior.isPresent()) return prior.get();

        Integer restaurants = db.queryForObject(
                "SELECT count(*) FROM users WHERE id = ? AND role = 'RESTAURANT'", Integer.class, req.restaurantId());
        if (restaurants == null || restaurants == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Restaurant not found");
        }
        BigDecimal total = req.total();
        if (req.items() != null && !req.items().isEmpty()) {
            total = req.items().stream()
                    .map(i -> i.price().multiply(BigDecimal.valueOf(i.quantity())))
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
        }
        if (total == null || total.signum() <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Provide items or a positive total");
        }
        UUID id = UUID.randomUUID();
        db.update("INSERT INTO orders(id, customer_id, restaurant_id, total, drop_lat, drop_lng) VALUES (?,?,?,?,?,?)",
                id, customerId, req.restaurantId(), total.setScale(2, RoundingMode.HALF_UP),
                req.deliveryLocation().lat(), req.deliveryLocation().lng());
        db.update("INSERT INTO idempotency_keys(customer_id, idem_key, request_hash, order_id) VALUES (?,?,?,?)",
                customerId, key, hash, id);
        return new Result(get(id), true);
    }

    private Optional<Result> replay(UUID customerId, String key, String hash) {
        var rows = db.query(
                "SELECT request_hash, order_id FROM idempotency_keys WHERE customer_id = ? AND idem_key = ?",
                (rs, n) -> new Object[]{rs.getString("request_hash"), rs.getObject("order_id", UUID.class)},
                customerId, key);
        if (rows.isEmpty()) return Optional.empty();
        if (!hash.equals(rows.get(0)[0])) {
            throw new ResponseStatusException(HttpStatusCode.valueOf(422),
                    "Idempotency-Key was already used with a different request");
        }
        return Optional.of(new Result(get((UUID) rows.get(0)[1]), false));
    }

    // ---------- read ----------

    public OrderView get(UUID id) {
        var rows = db.query("SELECT * FROM orders WHERE id = ?", VIEW, id);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Order not found");
        return rows.get(0);
    }

    public OrderView getFor(UUID id, UUID me, String role) {
        var o = get(id);
        boolean ok = role.equals("ADMIN") || me.equals(o.customerId())
                || me.equals(o.restaurantId()) || me.equals(o.riderId());
        if (!ok) throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Not your order");
        return o;
    }

    // ---------- status changes ----------

    public OrderView changeStatus(UUID orderId, UUID actor, String role, OrderStatus target) {
        tx.executeWithoutResult(s -> {
            var rows = db.query(
                    "SELECT customer_id, restaurant_id, rider_id, status, payment_status FROM orders WHERE id = ? FOR UPDATE",
                    (rs, n) -> new Locked(rs.getObject("customer_id", UUID.class),
                            rs.getObject("restaurant_id", UUID.class), rs.getObject("rider_id", UUID.class),
                            OrderStatus.valueOf(rs.getString("status")), rs.getString("payment_status")),
                    orderId);
            if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Order not found");
            Locked o = rows.get(0);

            boolean allowed = switch (role) {
                case "ADMIN" -> true;
                case "RESTAURANT" -> o.restaurantId().equals(actor)
                        && (target == OrderStatus.ACCEPTED || target == OrderStatus.READY || target == OrderStatus.CANCELLED);
                case "RIDER" -> actor.equals(o.riderId())
                        && (target == OrderStatus.PICKED_UP || target == OrderStatus.DELIVERED);
                case "CUSTOMER" -> o.customerId().equals(actor) && target == OrderStatus.CANCELLED
                        && (o.status() == OrderStatus.PLACED || o.status() == OrderStatus.ACCEPTED);
                default -> false;
            };
            if (!allowed) throw new ResponseStatusException(HttpStatus.FORBIDDEN, "You cannot do this to this order");
            if (!o.status().canMoveTo(target)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "Illegal transition " + o.status() + " -> " + target);
            }
            if (target == OrderStatus.ACCEPTED && !"PAID".equals(o.paymentStatus())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Payment has not succeeded yet");
            }

            db.update("UPDATE orders SET status = ? WHERE id = ?", target.name(), orderId);

            switch (target) {
                case READY -> {
                    db.update("UPDATE orders SET ready_at = now() WHERE id = ?", orderId);
                    db.update("INSERT INTO dispatch_jobs(order_id) VALUES (?) ON CONFLICT DO NOTHING", orderId);
                }
                case DELIVERED -> releaseRider(o.riderId());
                case CANCELLED -> {
                    releaseRider(o.riderId());
                    db.update("UPDATE offers SET status = 'EXPIRED' WHERE order_id = ? AND status = 'PENDING'", orderId);
                    db.update("DELETE FROM dispatch_jobs WHERE order_id = ?", orderId);
                }
                default -> { }
            }
        });
        return get(orderId);
    }

    private void releaseRider(UUID riderId) {
        if (riderId != null) {
            db.update("UPDATE riders SET active_orders = active_orders - 1 WHERE user_id = ? AND active_orders > 0", riderId);
        }
    }

    private static String sha256(String text) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}

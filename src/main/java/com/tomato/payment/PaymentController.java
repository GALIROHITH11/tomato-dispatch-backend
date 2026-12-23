package com.tomato.payment;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;

@RestController
public class PaymentController {
    @JsonIgnoreProperties(ignoreUnknown = true)
    record Event(String id, String type, Data data) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Data(@JsonProperty("order_id") UUID orderId, BigDecimal amount) {}

    private static final long TOLERANCE_SECONDS = 300;

    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final JsonMapper json;
    private final String secret;

    PaymentController(JdbcTemplate db, PlatformTransactionManager tm, JsonMapper json,
                      @Value("${app.webhook-secret}") String secret) {
        this.db = db;
        this.tx = new TransactionTemplate(tm);
        this.json = json;
        this.secret = secret;
    }

    @PostMapping("/api/payments/webhook")
    Map<String, String> webhook(@RequestBody byte[] raw,
                                @RequestHeader(value = "X-Signature", required = false) String signature) {
        verify(raw, signature);

        Event event;
        try {
            event = json.readValue(raw, Event.class);
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Malformed body");
        }
        if (event.id() == null || event.id().isBlank() || event.type() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Event id and type are required");
        }
        if (!"payment.succeeded".equals(event.type())) {
            return Map.of("status", "ignored");
        }
        if (event.data() == null || event.data().orderId() == null || event.data().amount() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "data.order_id and data.amount are required");
        }

        try {
            tx.executeWithoutResult(s -> process(event));
        } catch (DuplicateKeyException replayed) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Webhook event was already processed");
        }
        return Map.of("status", "ok");
    }

    private void process(Event event) {
        // The event id is unique, so a replay fails here and nothing else changes.
        db.update("INSERT INTO webhook_events(event_id) VALUES (?)", event.id());

        var rows = db.query("SELECT total, payment_status, status FROM orders WHERE id = ? FOR UPDATE",
                (rs, n) -> new Object[]{rs.getBigDecimal("total"), rs.getString("payment_status"), rs.getString("status")},
                event.data().orderId());
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Order not found");
        var row = rows.get(0);

        if (((BigDecimal) row[0]).compareTo(event.data().amount()) != 0) {
            throw new ResponseStatusException(HttpStatusCode.valueOf(422), "Amount does not match the order total");
        }
        if ("CANCELLED".equals(row[2])) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Order is cancelled");
        }
        if (!"PAID".equals(row[1])) {
            db.update("UPDATE orders SET payment_status = 'PAID' WHERE id = ?", event.data().orderId());
        }
    }

    private void verify(byte[] raw, String header) {
        if (header == null || header.isBlank()) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Missing X-Signature");
        }
        String t = null;
        String v1 = null;
        for (String part : header.split(",")) {
            String[] kv = part.trim().split("=", 2);
            if (kv.length == 2 && kv[0].equals("t")) t = kv[1];
            if (kv.length == 2 && kv[0].equals("v1")) v1 = kv[1];
        }
        if (t == null || v1 == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Malformed X-Signature");
        }
        long timestamp;
        try {
            timestamp = Long.parseLong(t);
        } catch (NumberFormatException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Malformed X-Signature");
        }
        if (Math.abs(Instant.now().getEpochSecond() - timestamp) > TOLERANCE_SECONDS) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Signature timestamp is too old or too new");
        }
        String expected;
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            mac.update((t + ".").getBytes(StandardCharsets.UTF_8));
            mac.update(raw);
            expected = HexFormat.of().formatHex(mac.doFinal());
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
        boolean same = MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8), v1.toLowerCase().getBytes(StandardCharsets.UTF_8));
        if (!same) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid signature");
    }
}

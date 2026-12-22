package com.tomato.auth;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/auth")
public class AuthController {
    record Register(@NotBlank @Email String email,
                    @NotBlank @Size(min = 8, max = 72) String password,
                    @NotBlank @Pattern(regexp = "CUSTOMER|RESTAURANT|RIDER") String role) {}
    record Login(@NotBlank String email, @NotBlank String password) {}
    record Token(UUID id, String token) {}
    private record User(UUID id, String role, String hash) {}

    private final JdbcTemplate db;
    private final PasswordEncoder passwords;
    private final TokenService tokens;

    AuthController(JdbcTemplate db, PasswordEncoder passwords, TokenService tokens) {
        this.db = db;
        this.passwords = passwords;
        this.tokens = tokens;
    }

    @PostMapping("/register")
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    Token register(@Valid @RequestBody Register r) {
        UUID id = UUID.randomUUID();
        db.update("INSERT INTO users(id, role, email, password_hash) VALUES (?,?,?,?)",
            id, r.role(), r.email().toLowerCase(), passwords.encode(r.password()));
        if (r.role().equals("RIDER")) {
            db.update("INSERT INTO riders(user_id, capacity) VALUES (?, 2)", id);
        }
        return new Token(id, tokens.issue(id, r.role()));
    }

    @PostMapping("/login")
    Token login(@Valid @RequestBody Login l) {
        var found = db.query("SELECT id, role, password_hash FROM users WHERE email = ?",
            (rs, n) -> new User(rs.getObject("id", UUID.class), rs.getString("role"), rs.getString("password_hash")),
            l.email().toLowerCase());
        if (found.isEmpty() || !passwords.matches(l.password(), found.get(0).hash())) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Wrong email or password");
        }
        var u = found.get(0);
        return new Token(u.id(), tokens.issue(u.id(), u.role()));
    }
}

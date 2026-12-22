package com.tomato.common;

import java.util.Map;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

@RestControllerAdvice
public class ApiExceptionHandler extends ResponseEntityExceptionHandler {

    @ExceptionHandler(DuplicateKeyException.class)
    ResponseEntity<Object> duplicate() {
        return ResponseEntity.status(409).body(body("CONFLICT", "Already exists"));
    }

    // Handles validation errors, bad JSON, 404s and ResponseStatusException in one format.
    @Override
    protected ResponseEntity<Object> handleExceptionInternal(
            Exception ex, Object ignored, HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        HttpStatus s = HttpStatus.valueOf(status.value());
        String message = ex instanceof ResponseStatusException r && r.getReason() != null
            ? r.getReason() : s.getReasonPhrase();
        return ResponseEntity.status(status).headers(headers).body(body(s.name(), message));
    }

    private static Object body(String code, String message) {
        return Map.of("error", Map.of("code", code, "message", message));
    }
}

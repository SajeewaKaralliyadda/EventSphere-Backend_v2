package com.eventsphere.shared;

import com.stripe.exception.StripeException;
import jakarta.mail.MessagingException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authorization.AuthorizationDeniedException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Centralised exception → HTTP status mapping for the entire EventSphere API.
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    // ── 400 Bad Request ──────────────────────────────────────────────────────

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, Object>> handleIllegalArgument(IllegalArgumentException ex) {
        log.warn("Bad request: {}", ex.getMessage());
        return buildError(HttpStatus.BAD_REQUEST, ex.getMessage());
    }

    @ExceptionHandler(IllegalStateException.class)
    public ResponseEntity<Map<String, Object>> handleIllegalState(IllegalStateException ex) {
        log.warn("Bad state: {}", ex.getMessage());
        return buildError(HttpStatus.BAD_REQUEST, ex.getMessage());
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<Map<String, Object>> handleValidation(MethodArgumentNotValidException ex) {
        Map<String, String> fieldErrors = new HashMap<>();
        for (FieldError fe : ex.getBindingResult().getFieldErrors()) {
            fieldErrors.put(fe.getField(), fe.getDefaultMessage());
        }
        Map<String, Object> body = new HashMap<>();
        body.put("status", 400);
        body.put("error", "Validation failed");
        body.put("fieldErrors", fieldErrors);
        body.put("timestamp", Instant.now().toString());
        return ResponseEntity.badRequest().body(body);
    }

    // ── 403 Forbidden ────────────────────────────────────────────────────────

    /**
     * Handles Spring Security 6.x {@link AuthorizationDeniedException} — thrown by
     * {@code @PreAuthorize} and the new AuthorizationManager API.
     * Without this handler the generic {@code Exception.class} handler catches it
     * and incorrectly returns 500 Internal Server Error.
     */
    @ExceptionHandler(AuthorizationDeniedException.class)
    public ResponseEntity<Map<String, Object>> handleAuthorizationDenied(AuthorizationDeniedException ex) {
        log.warn("Authorization denied: {}", ex.getMessage());
        return buildError(HttpStatus.FORBIDDEN, "Access denied: you do not have permission to perform this action.");
    }

    /**
     * Handles the legacy Spring Security {@link AccessDeniedException}.
     * Still thrown by filter-chain decisions and method-security in some paths.
     */
    @ExceptionHandler(AccessDeniedException.class)
    public ResponseEntity<Map<String, Object>> handleAccessDenied(AccessDeniedException ex) {
        log.warn("Access denied: {}", ex.getMessage());
        return buildError(HttpStatus.FORBIDDEN, "Access denied: you do not have permission to perform this action.");
    }

    @ExceptionHandler(SecurityException.class)
    public ResponseEntity<Map<String, Object>> handleSecurity(SecurityException ex) {
        log.warn("Security exception: {}", ex.getMessage());
        return buildError(HttpStatus.FORBIDDEN, ex.getMessage());
    }

    // ── 404 Not Found (via IAE variant) ─────────────────────────────────────

    // Repositories throw IllegalArgumentException("... not found").
    // The 400 handler above catches those — acceptable for an internal API.
    // Add a dedicated ResourceNotFoundException if fine-grained 404 is needed.

    // ── 502 Bad Gateway (Stripe) ─────────────────────────────────────────────

    @ExceptionHandler(StripeException.class)
    public ResponseEntity<Map<String, Object>> handleStripe(StripeException ex) {
        // RSK-06: never return the provider's raw message (it can disclose Stripe internals).
        return buildServerError(HttpStatus.BAD_GATEWAY,
                "The payment provider could not process this request.", ex);
    }

    // ── 500 Internal Server Error ─────────────────────────────────────────────

    @ExceptionHandler(MessagingException.class)
    public ResponseEntity<Map<String, Object>> handleMessaging(MessagingException ex) {
        // RSK-06: SMTP/transport details stay server-side only.
        return buildServerError(HttpStatus.INTERNAL_SERVER_ERROR,
                "The message could not be sent. Please try again later.", ex);
    }

    @ExceptionHandler(org.springframework.web.server.ResponseStatusException.class)
    public ResponseEntity<Map<String, Object>> handleResponseStatusException(org.springframework.web.server.ResponseStatusException ex) {
        log.warn("Response status exception: [{}] {}", ex.getStatusCode(), ex.getReason());
        Map<String, Object> body = new HashMap<>();
        body.put("status", ex.getStatusCode().value());
        body.put("error", ex.getReason() != null ? ex.getReason() : ex.getMessage());
        body.put("timestamp", Instant.now().toString());
        return ResponseEntity.status(ex.getStatusCode()).body(body);
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<Map<String, Object>> handleGeneric(Exception ex) {
        return buildServerError(HttpStatus.INTERNAL_SERVER_ERROR,
                "An unexpected error occurred. Please try again later.", ex);
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    private static ResponseEntity<Map<String, Object>> buildError(HttpStatus status, String message) {
        Map<String, Object> body = new HashMap<>();
        body.put("status", status.value());
        body.put("error", message);
        body.put("timestamp", Instant.now().toString());
        return ResponseEntity.status(status).body(body);
    }

    /**
     * RSK-06: for server-side faults, the client receives only a generic message plus a
     * correlation ID. The full exception (masked by the logging layer) is logged under the
     * same ID so operators can trace it without the details ever reaching the caller.
     */
    private static ResponseEntity<Map<String, Object>> buildServerError(
            HttpStatus status, String clientMessage, Exception ex) {
        String correlationId = UUID.randomUUID().toString();
        log.error("[{}] {} {}", correlationId, status.value(), ex.getClass().getSimpleName(), ex);
        Map<String, Object> body = new HashMap<>();
        body.put("status", status.value());
        body.put("error", clientMessage);
        body.put("correlationId", correlationId);
        body.put("timestamp", Instant.now().toString());
        return ResponseEntity.status(status).body(body);
    }
}

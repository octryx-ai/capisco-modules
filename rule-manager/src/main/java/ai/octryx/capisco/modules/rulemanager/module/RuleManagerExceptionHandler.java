package ai.octryx.capisco.modules.rulemanager.module;

import ai.octryx.capisco.moduleapi.ModuleDataSourceNotBoundException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;

/** Maps domain exceptions to structured HTTP responses for the Rule Management UI and API clients. */
@RestControllerAdvice(basePackages = "ai.octryx.capisco.modules.rulemanager")
public class RuleManagerExceptionHandler {

    public static final class ConflictException extends RuntimeException {
        private final String causeCode;
        private final Integer expectedVersion;
        private final Integer actualVersion;

        public ConflictException(String message, String causeCode, Integer expectedVersion, Integer actualVersion) {
            super(message);
            this.causeCode = causeCode;
            this.expectedVersion = expectedVersion;
            this.actualVersion = actualVersion;
        }

        public ConflictException(String message) {
            this(message, "CONFLICT", null, null);
        }

        public String causeCode() { return causeCode; }
        public Integer expectedVersion() { return expectedVersion; }
        public Integer actualVersion() { return actualVersion; }
    }

    public static final class ValidationException extends RuntimeException {
        private final List<Violation> violations;

        public record Violation(String field, String message) {}

        public ValidationException(List<Violation> violations) {
            super(violations.isEmpty() ? "Validation failed." : violations.get(0).message());
            this.violations = List.copyOf(violations);
        }

        public List<Violation> violations() {
            return violations;
        }
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, Object>> badRequest(IllegalArgumentException ex) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(Map.of("error", "BAD_REQUEST", "message", safeMessage(ex, "Invalid request.")));
    }

    @ExceptionHandler(NoSuchElementException.class)
    public ResponseEntity<Map<String, Object>> notFound(NoSuchElementException ex) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(Map.of("error", "NOT_FOUND", "message", safeMessage(ex, "Resource not found.")));
    }

    @ExceptionHandler(IllegalStateException.class)
    public ResponseEntity<Map<String, Object>> conflictState(IllegalStateException ex) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(Map.of("error", "CONFLICT", "message", safeMessage(ex, "Operation cannot be completed.")));
    }

    @ExceptionHandler(ConflictException.class)
    public ResponseEntity<Map<String, Object>> conflict(ConflictException ex) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error", "CONFLICT");
        body.put("cause", ex.causeCode());
        body.put("message", safeMessage(ex, "Concurrent update detected."));
        if (ex.expectedVersion() != null) body.put("expectedVersion", ex.expectedVersion());
        if (ex.actualVersion() != null) body.put("actualVersion", ex.actualVersion());
        return ResponseEntity.status(HttpStatus.CONFLICT).body(body);
    }

    @ExceptionHandler(ValidationException.class)
    public ResponseEntity<Map<String, Object>> invalid(ValidationException ex) {
        return ResponseEntity.status(HttpStatus.UNPROCESSABLE_ENTITY)
                .body(Map.of(
                        "error", "VALIDATION_FAILED",
                        "message", safeMessage(ex, "Validation failed."),
                        "violations", ex.violations()));
    }

    @ExceptionHandler(AccessDeniedException.class)
    public ResponseEntity<Map<String, Object>> forbidden(AccessDeniedException ex) {
        return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .body(Map.of("error", "FORBIDDEN", "message", safeMessage(ex, "Access denied.")));
    }

    @ExceptionHandler(ModuleDataSourceNotBoundException.class)
    public ResponseEntity<Map<String, Object>> unbound(ModuleDataSourceNotBoundException ex) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error", "DATA_SOURCE_NOT_BOUND");
        body.put("needKey", ex.getNeedKey());
        body.put("message", safeMessage(ex, "The required data source is not bound yet."));
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(body);
    }

    private static String safeMessage(Throwable ex, String fallback) {
        return ex.getMessage() != null && !ex.getMessage().isBlank() ? ex.getMessage() : fallback;
    }
}

package ma.antifraud.transaction.web;

import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.dao.DataAccessException;
import org.springframework.web.ErrorResponse;
import org.springframework.web.server.ResponseStatusException;

@RestControllerAdvice
public class ApiExceptionHandler {

    @ExceptionHandler(ma.antifraud.transaction.evaluation.EvaluationException.class)
    ResponseEntity<ApiError> evaluation(ma.antifraud.transaction.evaluation.EvaluationException ex, HttpServletRequest request) {
        int status = switch (ex.code()) {
            case CONFLICT, IN_PROGRESS -> 409;
            case CUSTOMER_NOT_FOUND -> 422;
            case CUSTOMER_UNAVAILABLE, RISK_UNAVAILABLE -> 503;
            case INVALID_RISK_RESPONSE -> 502;
        };
        var result = ResponseEntity.status(status);
        if (ex.code() == ma.antifraud.transaction.evaluation.EvaluationException.Code.IN_PROGRESS) result.header("Retry-After", "1");
        return result.body(ApiError.of(status, ex.code().name(), ex.code().name(), request, List.of()));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ResponseEntity<ApiError> fields(MethodArgumentNotValidException ex, HttpServletRequest request) {
        return error(400, "VALIDATION_ERROR", "Request validation failed", request,
            ex.getBindingResult().getFieldErrors().stream().map(f -> f.getField() + ": " + f.getDefaultMessage()).toList());
    }
    @ExceptionHandler({IllegalArgumentException.class, HttpMessageNotReadableException.class})
    ResponseEntity<ApiError> invalid(HttpServletRequest request) {
        return error(400, "VALIDATION_ERROR", "Invalid request values or body", request, List.of());
    }
    @ExceptionHandler(AccessDeniedException.class)
    ResponseEntity<ApiError> denied(HttpServletRequest request) {
        return error(403, "FORBIDDEN", "Access denied", request, List.of());
    }
    @ExceptionHandler(DataAccessException.class)
    ResponseEntity<ApiError> database(HttpServletRequest request) {
        return error(503, "DATABASE_UNAVAILABLE", "Database operation unavailable", request, List.of());
    }
    @ExceptionHandler(Exception.class)
    ResponseEntity<ApiError> other(Exception ex, HttpServletRequest request) {
        if (ex instanceof ErrorResponse spring) {
            int status = spring.getStatusCode().value();
            return error(status, "HTTP_" + status, "Request could not be processed", request, List.of());
        }
        org.slf4j.LoggerFactory.getLogger(getClass()).error("Request failed: {}", ex.getClass().getSimpleName());
        return error(500, "INTERNAL_ERROR", "Unexpected error", request, List.of());
    }
    private ResponseEntity<ApiError> error(int status, String code, String message, HttpServletRequest request, List<String> details) {
        return ResponseEntity.status(status).body(ApiError.of(status, code, message, request, details));
    }
}

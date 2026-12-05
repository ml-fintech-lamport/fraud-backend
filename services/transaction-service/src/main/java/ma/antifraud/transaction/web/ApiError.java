package ma.antifraud.transaction.web;

import java.time.Instant;
import java.util.List;
import jakarta.servlet.http.HttpServletRequest;

public record ApiError(Instant timestamp, int status, String error, String message,
        String path, String traceId, List<String> details) {
    public static ApiError of(int status, String code, String message, HttpServletRequest request, List<String> details) {
        return new ApiError(Instant.now(), status, code, message, request.getRequestURI(),
            (String) request.getAttribute("traceId"), details);
    }
}

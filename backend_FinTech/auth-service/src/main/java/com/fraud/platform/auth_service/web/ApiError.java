package com.fraud.platform.auth_service.web;

import java.time.Instant;
import java.util.List;

public record ApiError(Instant timestamp, int status, String error, String message,
                       String path, String traceId, List<String> details) {
}
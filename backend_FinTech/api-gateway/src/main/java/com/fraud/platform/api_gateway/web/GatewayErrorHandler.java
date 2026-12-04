package com.fraud.platform.api_gateway.web;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.webflux.error.ErrorWebExceptionHandler;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.net.ConnectException;
import java.util.concurrent.TimeoutException;

@Component
@Order(-2)
public class GatewayErrorHandler implements ErrorWebExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GatewayErrorHandler.class);

    private final ErrorWriter errors;

    public GatewayErrorHandler(ErrorWriter errors) {
        this.errors = errors;
    }

    @Override
    public Mono<Void> handle(ServerWebExchange exchange, Throwable ex) {
        int status = statusFor(ex);
        if (status >= 500) {
            log.warn("Erreur {} sur {} ({})", status, exchange.getRequest().getPath().value(),
                    ex.getClass().getSimpleName());
        }
        return errors.write(exchange, status, codeFor(status), messageFor(status));
    }

    private static int statusFor(Throwable ex) {
        if (ex instanceof ResponseStatusException rse) {
            return rse.getStatusCode().value();
        }
        for (Throwable t = ex; t != null; t = t.getCause()) {
            if (t instanceof TimeoutException || t.getClass().getSimpleName().contains("Timeout")) {
                return 504;
            }
        }
        for (Throwable t = ex; t != null; t = t.getCause()) {
            if (t instanceof ConnectException) {
                return 503;
            }
        }
        return 500;
    }

    private static String codeFor(int status) {
        return switch (status) {
            case 400, 413 -> "VALIDATION_ERROR";
            case 401 -> "UNAUTHORIZED";
            case 403 -> "FORBIDDEN";
            case 404 -> "NOT_FOUND";
            case 429 -> "RATE_LIMITED";
            case 503 -> "UPSTREAM_UNAVAILABLE";
            case 504 -> "UPSTREAM_TIMEOUT";
            default -> "INTERNAL_ERROR";
        };
    }

    private static String messageFor(int status) {
        return switch (status) {
            case 400 -> "Invalid request";
            case 401 -> "Authentication required";
            case 403 -> "Access denied";
            case 404 -> "Resource not found";
            case 413 -> "Request too large";
            case 429 -> "Too many requests";
            case 503 -> "Service temporarily unavailable";
            case 504 -> "Service did not respond in time";
            default -> "Unexpected error";
        };
    }
}
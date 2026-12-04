package com.fraud.platform.api_gateway.ratelimit;

final class TokenBucket {

    private final double capacity;
    private final double refillPerNano;
    private double tokens;
    private long lastNanos;

    TokenBucket(int perMinute, long nowNanos) {
        this.capacity = perMinute;
        this.refillPerNano = perMinute / 60_000_000_000.0;
        this.tokens = perMinute;
        this.lastNanos = nowNanos;
    }

    /** Renvoie 0 si la requête passe, sinon le nombre de secondes à attendre. */
    synchronized long tryConsume(long nowNanos) {
        tokens = Math.min(capacity, tokens + Math.max(0, nowNanos - lastNanos) * refillPerNano);
        lastNanos = nowNanos;
        if (tokens >= 1.0) {
            tokens -= 1.0;
            return 0;
        }
        double nanosToWait = (1.0 - tokens) / refillPerNano;
        return Math.max(1, (long) Math.ceil(nanosToWait / 1_000_000_000.0));
    }

    synchronized boolean idleSince(long nowNanos, long idleNanos) {
        return nowNanos - lastNanos > idleNanos;
    }
}
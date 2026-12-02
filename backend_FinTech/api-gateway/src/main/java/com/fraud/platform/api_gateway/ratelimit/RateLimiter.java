package com.fraud.platform.api_gateway.ratelimit;

import org.springframework.stereotype.Component;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

@Component
public class RateLimiter {

    private static final int MAX_KEYS = 100_000;
    private static final long IDLE_NANOS = TimeUnit.MINUTES.toNanos(10);

    private final ConcurrentHashMap<String, TokenBucket> buckets = new ConcurrentHashMap<>();
    private final AtomicLong calls = new AtomicLong();

    public RateLimiter(RateLimitProperties props) {
        if (props.perMinute() < 1 || props.systemPerMinute() < 1 || props.loginPerMinute() < 1) {
            throw new IllegalStateException("Les quotas de débit doivent être supérieurs ou égaux à 1");
        }
    }

    /** 0 = autorisé, sinon nombre de secondes avant le prochain essai. */
    public long check(String key, int perMinute) {
        long now = System.nanoTime();
        if (calls.incrementAndGet() % 1_000 == 0) {
            buckets.values().removeIf(bucket -> bucket.idleSince(now, IDLE_NANOS));
        }
        if (buckets.size() >= MAX_KEYS && !buckets.containsKey(key)) {
            return 60;   // table pleine : on refuse les nouvelles clés plutôt que de saturer la mémoire
        }
        return buckets.computeIfAbsent(key, k -> new TokenBucket(perMinute, now)).tryConsume(now);
    }
}
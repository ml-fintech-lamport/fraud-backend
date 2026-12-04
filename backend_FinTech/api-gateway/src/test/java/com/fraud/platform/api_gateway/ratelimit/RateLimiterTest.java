package com.fraud.platform.api_gateway.ratelimit;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class RateLimiterTest {

    private final RateLimiter limiter = new RateLimiter(new RateLimitProperties(5, 50, 3, 0));

    @Test
    void requests_pass_until_the_bucket_is_empty_then_a_wait_time_is_returned() {
        assertThat(limiter.check("k", 3)).isZero();
        assertThat(limiter.check("k", 3)).isZero();
        assertThat(limiter.check("k", 3)).isZero();
        assertThat(limiter.check("k", 3)).isGreaterThanOrEqualTo(1);
    }

    @Test
    void each_key_has_its_own_bucket() {
        for (int i = 0; i < 3; i++) limiter.check("a", 3);
        assertThat(limiter.check("a", 3)).isPositive();
        assertThat(limiter.check("b", 3)).isZero();
    }

    @Test
    void a_zero_quota_is_refused_at_startup_instead_of_silently_blocking_everything() {
        org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class,
                () -> new RateLimiter(new RateLimitProperties(0, 50, 3, 0)));
    }
}
package com.fraud.platform.api_gateway.ratelimit;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "gateway.rate-limit")
public record RateLimitProperties(int perMinute, int systemPerMinute, int loginPerMinute, int trustedProxies) {}
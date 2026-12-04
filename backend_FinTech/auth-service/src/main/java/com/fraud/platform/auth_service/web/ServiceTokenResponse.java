package com.fraud.platform.auth_service.web;

public record ServiceTokenResponse(String accessToken, String tokenType, long expiresIn) {
}
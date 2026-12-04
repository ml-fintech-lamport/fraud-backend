package com.fraud.platform.auth_service.web;

import com.fraud.platform.auth_service.user.Role;

public record TokenResponse(String accessToken, String refreshToken, String tokenType,
                            long expiresIn, Role role) {
}
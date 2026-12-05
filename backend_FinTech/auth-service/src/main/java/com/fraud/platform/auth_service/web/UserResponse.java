package com.fraud.platform.auth_service.web;

import com.fraud.platform.auth_service.user.Role;
import com.fraud.platform.auth_service.user.User;

import java.time.Instant;

public record UserResponse(Long id, String email, Role role, boolean active, Instant createdAt) {

    public static UserResponse from(User user) {
        return new UserResponse(user.getId(), user.getEmail(), user.getRole(),
                user.isActive(), user.getCreatedAt());
    }
}
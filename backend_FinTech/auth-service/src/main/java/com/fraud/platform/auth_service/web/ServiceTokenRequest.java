package com.fraud.platform.auth_service.web;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record ServiceTokenRequest(
        @NotBlank @Size(max = 254) String clientId,
        @NotBlank @Size(max = 200) String clientSecret) {
}
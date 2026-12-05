package com.fraud.platform.auth_service.web;

import jakarta.validation.constraints.NotNull;

public record StatusRequest(@NotNull Boolean active) {
}
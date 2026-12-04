package com.fraud.platform.customer_service.web;

import com.fraud.platform.customer_service.domain.CustomerStatus;
import com.fraud.platform.customer_service.domain.Segment;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record CustomerUpdateRequest(
        @NotBlank @Size(max = 200) @Pattern(regexp = "^[^\\p{Cntrl}<>]+$") String fullName,
        @NotBlank @Pattern(regexp = "^[A-Z]{2}$") String country,
        @NotNull Segment segment,
        @NotNull CustomerStatus status) {}
package com.fraud.platform.customer_service.web;

import com.fraud.platform.customer_service.domain.*;
import java.time.Instant;

public record CustomerDto(String customerId, String fullName, String country,
                          Segment segment, CustomerStatus status, Instant createdAt) {
    public static CustomerDto from(Customer c) {
        return new CustomerDto(c.getCustomerId(), c.getFullName(), c.getCountry(),
                c.getSegment(), c.getStatus(), c.getCreatedAt());
    }
}
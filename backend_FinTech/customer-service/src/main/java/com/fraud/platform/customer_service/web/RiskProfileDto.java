package com.fraud.platform.customer_service.web;

import com.fraud.platform.customer_service.domain.*;
import java.time.Instant;

public record RiskProfileDto(String customerId, RiskLevel riskLevel,
                             int transactionCount, int alertCount, Instant updatedAt) {
    public static RiskProfileDto from(RiskProfile r) {
        return new RiskProfileDto(r.getCustomerId(), r.getRiskLevel(),
                r.getTransactionCount(), r.getAlertCount(), r.getUpdatedAt());
    }
}
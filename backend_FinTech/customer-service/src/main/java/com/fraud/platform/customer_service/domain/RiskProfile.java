package com.fraud.platform.customer_service.domain;

import jakarta.persistence.*;
import java.time.Instant;

@Entity
@Table(name = "risk_profiles")
public class RiskProfile {

    @Id
    @Column(name = "customer_id", length = 12, updatable = false)
    private String customerId;

    @Enumerated(EnumType.STRING)
    @Column(name = "risk_level", nullable = false, length = 6)
    private RiskLevel riskLevel = RiskLevel.LOW;

    @Column(name = "transaction_count", nullable = false)
    private int transactionCount = 0;

    @Column(name = "alert_count", nullable = false)
    private int alertCount = 0;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt = Instant.now();

    protected RiskProfile() {}
    public RiskProfile(String customerId) { this.customerId = customerId; }

    public String getCustomerId() { return customerId; }
    public RiskLevel getRiskLevel() { return riskLevel; }
    public int getTransactionCount() { return transactionCount; }
    public int getAlertCount() { return alertCount; }
    public Instant getUpdatedAt() { return updatedAt; }
}
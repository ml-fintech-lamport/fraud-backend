package com.fraud.platform.customer_service.domain;

import jakarta.persistence.*;
import org.springframework.data.domain.Persistable;

import java.time.Instant;

@Entity
@Table(name = "customers")
public class Customer implements Persistable<String> {

    @Id
    @Column(name = "customer_id", length = 12, updatable = false)
    private String customerId;

    @Column(name = "full_name", nullable = false, length = 200)
    private String fullName;

    @Column(nullable = false, length = 2)
    private String country;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    private Segment segment;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    private CustomerStatus status = CustomerStatus.ACTIVE;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt = Instant.now();

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt = Instant.now();

    @Transient
    private boolean newEntity = true;

    protected Customer() {}   // exigé par JPA

    public Customer(String customerId, String fullName, String country, Segment segment) {
        this.customerId = customerId;
        this.fullName = fullName;
        this.country = country;
        this.segment = segment;
    }

    @Override public String getId() { return customerId; }
    @Override public boolean isNew() { return newEntity; }

    @PostPersist
    @PostLoad
    void markNotNew() { this.newEntity = false; }

    public String getCustomerId() { return customerId; }
    public String getFullName() { return fullName; }
    public String getCountry() { return country; }
    public Segment getSegment() { return segment; }
    public CustomerStatus getStatus() { return status; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }

    public void update(String fullName, String country, Segment segment, CustomerStatus status) {
        this.fullName = fullName;
        this.country = country;
        this.segment = segment;
        this.status = status;
        this.updatedAt = Instant.now();
    }
}
package com.fraud.platform.customer_service.repository;

import com.fraud.platform.customer_service.domain.Customer;
import com.fraud.platform.customer_service.domain.RiskLevel;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface CustomerRepository extends JpaRepository<Customer, String> {

    Page<Customer> findAllByOrderByCreatedAtDesc(Pageable pageable);

    @Query(value = """
            select c from Customer c
            join RiskProfile r on r.customerId = c.customerId
            where r.riskLevel = :level
            order by c.createdAt desc
            """,
            countQuery = """
            select count(c) from Customer c
            join RiskProfile r on r.customerId = c.customerId
            where r.riskLevel = :level
            """)
    Page<Customer> findByRiskLevel(@Param("level") RiskLevel level, Pageable pageable);
}
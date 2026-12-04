package com.fraud.platform.customer_service.repository;

import com.fraud.platform.customer_service.domain.RiskProfile;
import org.springframework.data.jpa.repository.JpaRepository;

public interface RiskProfileRepository extends JpaRepository<RiskProfile, String> {}
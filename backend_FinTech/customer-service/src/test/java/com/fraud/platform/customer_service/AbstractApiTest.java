package com.fraud.platform.customer_service;

import com.fraud.platform.customer_service.domain.Customer;
import com.fraud.platform.customer_service.domain.RiskProfile;
import com.fraud.platform.customer_service.domain.Segment;
import com.fraud.platform.customer_service.repository.CustomerRepository;
import com.fraud.platform.customer_service.repository.RiskProfileRepository;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.jdbc.core.simple.JdbcClient;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;

@SpringBootTest(properties = {"DB_PASSWORD=unused", "outbox.relay.enabled=false"})
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
abstract class AbstractApiTest {
    @org.springframework.test.context.bean.override.mockito.MockitoBean
    org.springframework.security.oauth2.jwt.JwtDecoder jwtDecoder;


    protected static final String URL = "/api/v1/customers";

    @Autowired protected MockMvc mvc;
    @Autowired protected CustomerRepository customers;
    @Autowired protected RiskProfileRepository riskProfiles;
    @Autowired protected JdbcClient jdbc;

    @BeforeEach
    void cleanDatabase() {
        jdbc.sql("DELETE FROM outbox_events").update();
        riskProfiles.deleteAll();
        customers.deleteAll();
    }
    /** Simule un jeton déjà validé, avec le rôle demandé (ROLE_ADMIN, ROLE_SERVICE...). */
    protected static RequestPostProcessor as(String role) {
        return jwt()
                .jwt(j -> j.subject("42").claim("email", role.toLowerCase() + "@test.internal"))
                .authorities(new SimpleGrantedAuthority("ROLE_" + role));
    }

    protected static String newBody(String id, String name, String country, String segment) {
        return """
                {"customerId":"%s","fullName":"%s","country":"%s","segment":"%s"}
                """.formatted(id, name, country, segment);
    }

    protected static String updateBody(String name, String country, String segment, String status) {
        return """
                {"fullName":"%s","country":"%s","segment":"%s","status":"%s"}
                """.formatted(name, country, segment, status);
    }

    /** Insère un client et sa fiche de risque directement en base (plus rapide que par l'API). */
    protected void seed(String id) {
        customers.saveAndFlush(new Customer(id, "Seed " + id, "MA", Segment.RETAIL));
        riskProfiles.save(new RiskProfile(id));
    }
}
package com.fraud.platform.auth_service;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

@Testcontainers
@SpringBootTest(properties = {
		"BOOTSTRAP_SYSTEM_PASSWORD=system-test-password-1",
		"BOOTSTRAP_ANALYST_PASSWORD=analyst-test-password-1",
		"BOOTSTRAP_ADMIN_PASSWORD=admin-test-password-1",
})
class AuthServiceApplicationTests extends TestSigningKeys {

	@Container
	@ServiceConnection
	static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:16");

	@Test
	void contextLoads() {
	}

}

package com.fraud.platform.auth_service.account;

import com.fraud.platform.auth_service.TestSigningKeys;

import com.fraud.platform.auth_service.user.UserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Testcontainers
@SpringBootTest(properties = {
        "BOOTSTRAP_SYSTEM_PASSWORD=system-test-password-1",
        "BOOTSTRAP_ANALYST_PASSWORD=analyst-test-password-1",
        "BOOTSTRAP_ADMIN_PASSWORD=admin-test-password-1"
})
class AccountsIntegrationTest extends TestSigningKeys {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16");

    @Autowired UserRepository users;
    @Autowired AuthenticationService authentication;
    @Autowired BootstrapAccountsInitializer initializer;

    @Test
    void startupCreatesFourAccountsOnlyOnce() throws Exception {
        assertThat(users.count()).isEqualTo(4);

        initializer.run(null);

        assertThat(users.count()).isEqualTo(4);
    }

    @Test
    void passwordsAreStoredHashedNeverInClear() {
        var admin = users.findByEmail("admin@bank.internal").orElseThrow();

        assertThat(admin.getPasswordHash()).startsWith("$2").doesNotContain("admin-test-password-1");
    }

    @Test
    void goodLoginWorks() {
        var user = authentication.authenticate("admin@bank.internal", "admin-test-password-1");

        assertThat(user.getEmail()).isEqualTo("admin@bank.internal");
    }

    @Test
    void twentyParallelWrongPasswordsLockTheAccount() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(20);
        List<Future<Boolean>> results = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            Callable<Boolean> attempt = () -> {
                try {
                    authentication.authenticate("analyst2@bank.internal", "wrong-password");
                    return false;
                } catch (InvalidCredentialsException e) {
                    return true;
                }
            };
            results.add(pool.submit(attempt));
        }
        for (Future<Boolean> f : results) {
            assertThat(f.get()).isTrue();
        }
        pool.shutdown();

        var locked = users.findByEmail("analyst2@bank.internal").orElseThrow();
        assertThat(locked.getLockedUntil()).isNotNull();
        assertThatThrownBy(() -> authentication.authenticate("analyst2@bank.internal", "analyst-test-password-1"))
                .isInstanceOf(InvalidCredentialsException.class);
    }
}
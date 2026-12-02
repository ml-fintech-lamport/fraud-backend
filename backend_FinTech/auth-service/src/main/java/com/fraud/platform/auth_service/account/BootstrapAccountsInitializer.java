package com.fraud.platform.auth_service.account;

import com.fraud.platform.auth_service.user.Role;
import com.fraud.platform.auth_service.user.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

@Component
public class BootstrapAccountsInitializer implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(BootstrapAccountsInitializer.class);
    private static final int MIN_PASSWORD_LENGTH = 12;
    private static final int MIN_SERVICE_SECRET_LENGTH = 24;

    private final UserService userService;
    private final UserRepository users;
    private final PasswordEncoder encoder;
    private final String systemPassword;
    private final String analystPassword;
    private final String adminPassword;
    private final String transactionServiceSecret;

    public BootstrapAccountsInitializer(UserRepository users,
                                        PasswordEncoder encoder,
                                        UserService userService,
                                        @Value("${BOOTSTRAP_SYSTEM_PASSWORD:}") String systemPassword,
                                        @Value("${BOOTSTRAP_ANALYST_PASSWORD:}") String analystPassword,
                                        @Value("${BOOTSTRAP_ADMIN_PASSWORD:}") String adminPassword,
                                        @Value("${BOOTSTRAP_SERVICE_TRANSACTION_PASSWORD:}") String transactionServiceSecret) {
        this.users = users;
        this.encoder = encoder;
        this.userService = userService;
        this.systemPassword = systemPassword;
        this.analystPassword = analystPassword;
        this.adminPassword = adminPassword;
        this.transactionServiceSecret = transactionServiceSecret;
    }

    @Override
    public void run(ApplicationArguments args) {
        create("system@bank.internal", Role.SYSTEM, systemPassword,
                "BOOTSTRAP_SYSTEM_PASSWORD", MIN_PASSWORD_LENGTH);
        create("analyst1@bank.internal", Role.ANALYST, analystPassword,
                "BOOTSTRAP_ANALYST_PASSWORD", MIN_PASSWORD_LENGTH);
        create("analyst2@bank.internal", Role.ANALYST, analystPassword,
                "BOOTSTRAP_ANALYST_PASSWORD", MIN_PASSWORD_LENGTH);
        create("admin@bank.internal", Role.ADMIN, adminPassword,
                "BOOTSTRAP_ADMIN_PASSWORD", MIN_PASSWORD_LENGTH);
        create("transaction-service@service.internal", Role.SERVICE, transactionServiceSecret,
                "BOOTSTRAP_SERVICE_TRANSACTION_PASSWORD", MIN_SERVICE_SECRET_LENGTH);
    }

    private void create(String email, Role role, String secret, String variableName, int minLength) {
        if (users.existsByEmail(email)) {
            return;
        }
        if (secret == null || secret.length() < minLength) {
            log.warn("Compte {} non créé : la variable {} est absente ou fait moins de {} caractères",
                    email, variableName, minLength);
            return;
        }
        try {
            userService.createFromBootstrap(email, encoder.encode(secret), role);
            log.info("Compte de départ créé : {} ({})", email, role);
        } catch (DataIntegrityViolationException e) {
            log.info("Compte {} déjà présent, création ignorée", email);
        }
    }
}
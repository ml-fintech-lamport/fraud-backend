package com.fraud.platform.auth_service.account;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Set;

@Component
public class PasswordPolicy {

    private static final int MIN_LENGTH = 12;
    private static final int MAX_BYTES = 72; // limite de BCrypt
    private static final Set<String> COMMON = Set.of(
            "password1234", "passw0rd1234", "123456789012", "azerty123456",
            "qwerty123456", "motdepasse12", "changeme1234", "administrator");

    public void check(String email, String password) {
        if (password == null || password.length() < MIN_LENGTH) {
            throw weak("Password must contain at least " + MIN_LENGTH + " characters");
        }
        if (password.getBytes(StandardCharsets.UTF_8).length > MAX_BYTES) {
            throw weak("Password must not exceed " + MAX_BYTES + " bytes");
        }
        String lower = password.toLowerCase(Locale.ROOT);
        int at = email.indexOf('@');
        String localPart = at > 0 ? email.substring(0, at).toLowerCase(Locale.ROOT) : "";
        if (localPart.length() >= 3 && lower.contains(localPart)) {
            throw weak("Password must not contain the email name");
        }
        if (COMMON.contains(lower)) {
            throw weak("Password is too common");
        }
    }

    private static ResponseStatusException weak(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }
}
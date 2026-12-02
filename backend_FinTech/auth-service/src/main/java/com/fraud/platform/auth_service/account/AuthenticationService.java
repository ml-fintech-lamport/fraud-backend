package com.fraud.platform.auth_service.account;

import com.fraud.platform.auth_service.user.User;
import com.fraud.platform.auth_service.user.UserRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

@Service
public class AuthenticationService {

    private final UserRepository users;
    private final PasswordEncoder encoder;
    private final Clock clock;
    private final AccountLockRecorder lockRecorder;
    private final int maxFailures;
    private final Duration lockDuration;
    private final String dummyHash;

    public AuthenticationService(UserRepository users,
                                 PasswordEncoder encoder,
                                 Clock clock,
                                 AccountLockRecorder lockRecorder,
                                 @Value("${auth.login.max-failures:5}") int maxFailures,
                                 @Value("${auth.login.lock-minutes:15}") long lockMinutes) {
        this.users = users;
        this.encoder = encoder;
        this.clock = clock;
        this.lockRecorder = lockRecorder;
        this.maxFailures = maxFailures;
        this.lockDuration = Duration.ofMinutes(lockMinutes);
        this.dummyHash = encoder.encode("not-a-real-password");
    }

    @Transactional(noRollbackFor = InvalidCredentialsException.class)
    public User authenticate(String email, String rawPassword) {
        Instant now = clock.instant();
        User user = users.findByEmail(email).orElse(null);

        if (user == null) {
            encoder.matches(rawPassword, dummyHash);
            throw new InvalidCredentialsException();
        }
        if (!user.isActive() || user.isLockedAt(now)) {
            throw new InvalidCredentialsException();
        }
        if (!encoder.matches(rawPassword, user.getPasswordHash())) {
            users.incrementFailures(user.getId());
            lockRecorder.lockIfThreshold(user.getId(), now.plus(lockDuration), maxFailures);
            throw new InvalidCredentialsException();
        }

        users.resetFailures(user.getId());
        return user;
    }
}
package com.fraud.platform.auth_service.account;

import com.fraud.platform.auth_service.outbox.OutboxService;
import com.fraud.platform.auth_service.user.UserRepository;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Map;

@Component
public class AccountLockRecorder {

    private final UserRepository users;
    private final OutboxService outbox;

    public AccountLockRecorder(UserRepository users, OutboxService outbox) {
        this.users = users;
        this.outbox = outbox;
    }

    /** Verrouille si le seuil est atteint ; dans ce cas, l'événement est écrit dans la même transaction. */
    @Transactional
    public void lockIfThreshold(Long userId, Instant until, int maxFailures) {
        if (users.lockIfThreshold(userId, until, maxFailures) == 1) {
            outbox.record("user.locked", Map.of(
                    "user_id", userId,
                    "failed_attempts", maxFailures,
                    "locked_until", until.toString()));
        }
    }
}
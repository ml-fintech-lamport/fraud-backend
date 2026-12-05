package com.fraud.platform.auth_service.account;

import com.fraud.platform.auth_service.outbox.OutboxService;
import com.fraud.platform.auth_service.token.RefreshTokenRepository;
import com.fraud.platform.auth_service.user.Role;
import com.fraud.platform.auth_service.user.User;
import com.fraud.platform.auth_service.user.UserRepository;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.Locale;
import java.util.Map;

@Service
public class UserService {

    private final UserRepository users;
    private final RefreshTokenRepository tokens;
    private final PasswordEncoder encoder;
    private final PasswordPolicy policy;
    private final OutboxService outbox;

    public UserService(UserRepository users, RefreshTokenRepository tokens, PasswordEncoder encoder,
                       PasswordPolicy policy, OutboxService outbox) {
        this.users = users;
        this.tokens = tokens;
        this.encoder = encoder;
        this.policy = policy;
        this.outbox = outbox;
    }

    /** Création par un ADMIN : l'utilisateur et l'événement sont écrits dans la même transaction. */
    @Transactional
    public User create(String email, String password, Role role, String createdBy) {
        if (role == Role.SERVICE) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Service accounts cannot be created through the API");
        }
        String normalized = email.trim().toLowerCase(Locale.ROOT);
        policy.check(normalized, password);
        if (users.existsByEmail(normalized)) {
            throw emailTaken();
        }
        try {
            User user = users.save(new User(normalized, encoder.encode(password), role));
            recordCreated(user, createdBy);
            return user;
        } catch (DataIntegrityViolationException e) {
            throw emailTaken(); // deux créations simultanées : la base tranche, la transaction est annulée
        }
    }

    /** Comptes de départ : même mécanisme, auteur "system". Pas d'événement pour les comptes SERVICE. */
    @Transactional
    public User createFromBootstrap(String email, String passwordHash, Role role) {
        User user = users.save(new User(email, passwordHash, role));
        if (role != Role.SERVICE) {
            recordCreated(user, "system");
        }
        return user;
    }

    public Page<User> list(int page, int size) {
        return users.findAll(PageRequest.of(Math.max(page, 0), Math.min(Math.max(size, 1), 100),
                Sort.by("id")));
    }

    @Transactional
    public User setActive(Long id, boolean active, String actingUserId, String changedBy) {
        User user = users.findById(id).orElseThrow(() ->
                new ResponseStatusException(HttpStatus.NOT_FOUND, "User not found"));
        if (!active && String.valueOf(id).equals(actingUserId)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "You cannot disable your own account");
        }
        boolean wasActive = user.isActive();
        if (wasActive == active) {
            return user; // rien ne change : pas d'écriture, pas d'événement
        }
        users.setActive(id, active);
        if (!active) {
            tokens.revokeAllForUser(id);
        }
        outbox.record("user.status_changed", Map.of(
                "user_id", id,
                "old_active", wasActive,
                "new_active", active,
                "changed_by", changedBy));
        return users.findById(id).orElseThrow();
    }

    private void recordCreated(User user, String createdBy) {
        outbox.record("user.created", Map.of(
                "user_id", user.getId(),
                "role", user.getRole().name(),
                "created_by", createdBy));
    }

    private static ResponseStatusException emailTaken() {
        return new ResponseStatusException(HttpStatus.CONFLICT, "Email already in use");
    }
}
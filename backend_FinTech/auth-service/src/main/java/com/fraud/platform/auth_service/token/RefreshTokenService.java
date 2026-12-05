package com.fraud.platform.auth_service.token;

import com.fraud.platform.auth_service.account.InvalidCredentialsException;
import com.fraud.platform.auth_service.user.User;
import com.fraud.platform.auth_service.user.UserRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.UUID;

@Service
public class RefreshTokenService {

    private static final SecureRandom RANDOM = new SecureRandom();

    private final RefreshTokenRepository tokens;
    private final UserRepository users;
    private final Clock clock;
    private final Duration ttl;

    public RefreshTokenService(RefreshTokenRepository tokens, UserRepository users, Clock clock,
                               @Value("${auth.jwt.refresh-ttl-hours:8}") long ttlHours) {
        this.tokens = tokens;
        this.users = users;
        this.clock = clock;
        this.ttl = Duration.ofHours(ttlHours);
    }

    public record Rotation(User user, String refreshToken) {
    }

    /** Nouvelle connexion : on ouvre une nouvelle "famille" de jetons. */
    @Transactional
    public String issueNewFamily(User user) {
        return create(user.getId(), UUID.randomUUID().toString());
    }

    /**
     * noRollbackFor : quand on détecte un rejeu, on révoque la famille PUIS on lève l'exception.
     * Sans cette option, l'exception annulerait la révocation.
     */
    @Transactional(noRollbackFor = InvalidCredentialsException.class)
    public Rotation rotate(String rawToken) {
        Instant now = clock.instant();
        RefreshToken current = tokens.findByTokenHash(hash(rawToken))
                .orElseThrow(InvalidCredentialsException::new);

        if (current.isRevoked() || current.getExpiresAt().isBefore(now)) {
            throw new InvalidCredentialsException();
        }
        if (current.isUsed() || tokens.markUsed(current.getId()) == 0) {
            tokens.revokeFamily(current.getFamilyId()); // rejeu détecté
            throw new InvalidCredentialsException();
        }
        User user = users.findById(current.getUserId()).filter(User::isActive).orElse(null);
        if (user == null) {
            tokens.revokeFamily(current.getFamilyId());
            throw new InvalidCredentialsException();
        }
        return new Rotation(user, create(user.getId(), current.getFamilyId()));
    }

    private String create(Long userId, String familyId) {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        String raw = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        tokens.save(new RefreshToken(userId, hash(raw), familyId, clock.instant().plus(ttl)));
        return raw;
    }

    /** Logout : révoque toute la famille, seulement si le jeton appartient bien à l'appelant. */
    @Transactional
    public void revoke(String rawToken, Long userId) {
        tokens.findByTokenHash(hash(rawToken))
                .filter(t -> t.getUserId().equals(userId))
                .ifPresent(t -> tokens.revokeFamily(t.getFamilyId()));
    }

    public static String hash(String raw) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(raw.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
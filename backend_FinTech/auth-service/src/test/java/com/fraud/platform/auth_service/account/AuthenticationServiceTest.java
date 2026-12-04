package com.fraud.platform.auth_service.account;

import com.fraud.platform.auth_service.user.Role;
import com.fraud.platform.auth_service.user.User;
import com.fraud.platform.auth_service.user.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AuthenticationServiceTest {

    private static final Instant NOW = Instant.parse("2026-11-01T10:00:00Z");

    private final PasswordEncoder encoder = new BCryptPasswordEncoder(4);
    private UserRepository users;
    private AuthenticationService service;
    private User analyst;
    private AccountLockRecorder lockRecorder;

    @BeforeEach
    void setUp() {
        users = mock(UserRepository.class);
        lockRecorder = mock(AccountLockRecorder.class);
        Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
        service = new AuthenticationService(users, encoder, clock, lockRecorder, 5, 15);
        analyst = new User("analyst@bank.internal", encoder.encode("correct-password-1"), Role.ANALYST);
        ReflectionTestUtils.setField(analyst, "id", 1L);
        when(users.findByEmail("analyst@bank.internal")).thenReturn(Optional.of(analyst));
    }

    @Test
    void goodPasswordSucceedsAndResetsCounter() {
        User result = service.authenticate("analyst@bank.internal", "correct-password-1");

        assertThat(result.getEmail()).isEqualTo("analyst@bank.internal");
        verify(users).resetFailures(1L);
    }

    @Test
    void wrongPasswordIsRefusedAndCounted() {
        assertThatThrownBy(() -> service.authenticate("analyst@bank.internal", "wrong"))
                .isInstanceOf(InvalidCredentialsException.class);

        verify(users).incrementFailures(1L);
        verify(lockRecorder).lockIfThreshold(eq(1L), eq(NOW.plusSeconds(15 * 60)), eq(5));
    }

    @Test
    void unknownEmailGivesTheSameError() {
        when(users.findByEmail("nobody@bank.internal")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.authenticate("nobody@bank.internal", "whatever"))
                .isInstanceOf(InvalidCredentialsException.class)
                .hasMessage("Invalid credentials");
        verify(users, never()).incrementFailures(any());
    }

    @Test
    void inactiveAccountIsRefusedEvenWithGoodPassword() {
        ReflectionTestUtils.setField(analyst, "active", false);

        assertThatThrownBy(() -> service.authenticate("analyst@bank.internal", "correct-password-1"))
                .isInstanceOf(InvalidCredentialsException.class);
        verify(users, never()).resetFailures(any());
    }

    @Test
    void lockedAccountIsRefusedEvenWithGoodPassword() {
        ReflectionTestUtils.setField(analyst, "lockedUntil", NOW.plusSeconds(60));

        assertThatThrownBy(() -> service.authenticate("analyst@bank.internal", "correct-password-1"))
                .isInstanceOf(InvalidCredentialsException.class);
        verify(users, never()).resetFailures(any());
        verify(users, never()).incrementFailures(any());
    }

    @Test
    void expiredLockDoesNotBlockAnymore() {
        ReflectionTestUtils.setField(analyst, "lockedUntil", NOW.minusSeconds(1));

        User result = service.authenticate("analyst@bank.internal", "correct-password-1");

        assertThat(result.getEmail()).isEqualTo("analyst@bank.internal");
        verify(users).resetFailures(1L);
        verify(lockRecorder, never()).lockIfThreshold(any(), any(), anyInt());
    }
}
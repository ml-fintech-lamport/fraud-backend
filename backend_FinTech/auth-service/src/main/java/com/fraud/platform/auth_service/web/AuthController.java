package com.fraud.platform.auth_service.web;

import com.fraud.platform.auth_service.account.AuthenticationService;
import com.fraud.platform.auth_service.account.InvalidCredentialsException;
import com.fraud.platform.auth_service.security.JwtService;
import com.fraud.platform.auth_service.token.RefreshTokenService;
import com.fraud.platform.auth_service.user.Role;
import com.fraud.platform.auth_service.user.User;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

import java.util.Locale;

@RestController
@RequestMapping("/api/v1/auth")
class AuthController {

    private final AuthenticationService authentication;
    private final JwtService jwtService;
    private final RefreshTokenService refreshTokens;

    AuthController(AuthenticationService authentication, JwtService jwtService,
                   RefreshTokenService refreshTokens) {
        this.authentication = authentication;
        this.jwtService = jwtService;
        this.refreshTokens = refreshTokens;
    }

    @PostMapping("/login")
    TokenResponse login(@Valid @RequestBody LoginRequest request) {
        String email = request.email().trim().toLowerCase(Locale.ROOT);
        User user = authentication.authenticate(email, request.password());
        if (user.getRole() == Role.SERVICE) {
            throw new InvalidCredentialsException();
        }
        return tokensFor(user, refreshTokens.issueNewFamily(user));
    }

    @PostMapping("/refresh")
    TokenResponse refresh(@Valid @RequestBody RefreshRequest request) {
        RefreshTokenService.Rotation rotation = refreshTokens.rotate(request.refreshToken());
        return tokensFor(rotation.user(), rotation.refreshToken());
    }

    @PostMapping("/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void logout(@Valid @RequestBody RefreshRequest request, @AuthenticationPrincipal Jwt jwt) {
        refreshTokens.revoke(request.refreshToken(), Long.valueOf(jwt.getSubject()));
    }

    private TokenResponse tokensFor(User user, String refreshToken) {
        return new TokenResponse(
                jwtService.generateAccessToken(user),
                refreshToken,
                "Bearer",
                jwtService.accessTtl().toSeconds(),
                user.getRole());
    }
}
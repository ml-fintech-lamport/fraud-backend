package com.fraud.platform.auth_service.web;

import com.fraud.platform.auth_service.account.AuthenticationService;
import com.fraud.platform.auth_service.account.InvalidCredentialsException;
import com.fraud.platform.auth_service.security.JwtService;
import com.fraud.platform.auth_service.user.Role;
import com.fraud.platform.auth_service.user.User;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Locale;

@RestController
@RequestMapping("/internal/auth")
class InternalAuthController {

    private final AuthenticationService authentication;
    private final JwtService jwtService;

    InternalAuthController(AuthenticationService authentication, JwtService jwtService) {
        this.authentication = authentication;
        this.jwtService = jwtService;
    }

    @PostMapping("/service-token")
    ServiceTokenResponse serviceToken(@Valid @RequestBody ServiceTokenRequest request) {
        String clientId = request.clientId().trim().toLowerCase(Locale.ROOT);
        User account = authentication.authenticate(clientId, request.clientSecret());
        if (account.getRole() != Role.SERVICE) {
            throw new InvalidCredentialsException();
        }
        return new ServiceTokenResponse(
                jwtService.generateAccessToken(account),
                "Bearer",
                jwtService.accessTtl().toSeconds());
    }
}
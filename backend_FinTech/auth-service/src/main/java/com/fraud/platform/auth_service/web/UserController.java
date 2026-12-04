package com.fraud.platform.auth_service.web;

import com.fraud.platform.auth_service.account.UserService;
import com.fraud.platform.auth_service.user.User;
import jakarta.validation.Valid;
import org.springframework.data.domain.Page;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/auth/users")
class UserController {

    private final UserService service;

    UserController(UserService service) {
        this.service = service;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    UserResponse create(@Valid @RequestBody CreateUserRequest request, @AuthenticationPrincipal Jwt jwt) {
        return UserResponse.from(service.create(request.email(), request.password(), request.role(), jwt.getSubject()));
    }

    @GetMapping
    UsersPage list(@RequestParam(defaultValue = "0") int page,
                   @RequestParam(defaultValue = "20") int size) {
        Page<User> result = service.list(page, size);
        return new UsersPage(result.map(UserResponse::from).getContent(),
                result.getNumber(), result.getSize(), result.getTotalElements());
    }

    @PatchMapping("/{id}/status")
    UserResponse changeStatus(@PathVariable Long id,
                              @Valid @RequestBody StatusRequest request,
                              @AuthenticationPrincipal Jwt jwt) {
        return UserResponse.from(service.setActive(id, request.active(), jwt.getSubject(), jwt.getSubject()));
    }


}
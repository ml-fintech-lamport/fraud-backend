package com.fraud.platform.customer_service.web;

import com.fraud.platform.customer_service.domain.RiskLevel;
import com.fraud.platform.customer_service.service.CustomerService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/customers")
public class CustomerController {

    private final CustomerService service;

    public CustomerController(CustomerService service) {
        this.service = service;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public CustomerDto create(@Valid @RequestBody CustomerRequest request,
                              @AuthenticationPrincipal Jwt jwt) {
        return CustomerDto.from(service.create(request, actor(jwt)));
    }

    @GetMapping
    public CustomerPage list(@RequestParam(defaultValue = "0") int page,
                             @RequestParam(defaultValue = "20") int size,
                             @RequestParam(required = false) RiskLevel riskLevel) {
        return service.list(page, size, riskLevel);
    }

    @GetMapping("/{customerId}")
    public CustomerDto get(@PathVariable String customerId) {
        return CustomerDto.from(service.get(customerId));
    }

    @PutMapping("/{customerId}")
    public CustomerDto update(@PathVariable String customerId,
                              @Valid @RequestBody CustomerUpdateRequest request,
                              @AuthenticationPrincipal Jwt jwt) {
        return CustomerDto.from(service.update(customerId, request, actor(jwt)));
    }

    @GetMapping("/{customerId}/risk-profile")
    public RiskProfileDto riskProfile(@PathVariable String customerId) {
        return RiskProfileDto.from(service.riskProfile(customerId));
    }

    private static String actor(Jwt jwt) {
        return jwt.getSubject();
    }
}
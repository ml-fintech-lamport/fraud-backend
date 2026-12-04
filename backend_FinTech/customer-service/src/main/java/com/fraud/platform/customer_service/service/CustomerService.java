package com.fraud.platform.customer_service.service;

import com.fraud.platform.customer_service.domain.*;
import com.fraud.platform.customer_service.repository.CustomerRepository;
import com.fraud.platform.customer_service.repository.RiskProfileRepository;
import com.fraud.platform.customer_service.web.*;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import com.fraud.platform.customer_service.outbox.OutboxWriter;
import java.util.Map;

@Service
public class CustomerService {

    private static final Pattern ID_FORMAT = Pattern.compile("^C-[0-9]{1,10}$");

    private final CustomerRepository customers;
    private final RiskProfileRepository riskProfiles;
    private final OutboxWriter outbox;

    public CustomerService(CustomerRepository customers, RiskProfileRepository riskProfiles, OutboxWriter outbox) {
        this.customers = customers;
        this.riskProfiles = riskProfiles;
        this.outbox = outbox;
    }

    @Transactional
    public Customer create(CustomerRequest req, String actor) {
        if (customers.existsById(req.customerId())) {
            throw conflict();
        }
        Customer customer = new Customer(req.customerId(), req.fullName().strip(),
                req.country(), req.segment());
        try {
            customers.saveAndFlush(customer);
        } catch (DataIntegrityViolationException e) {
            throw conflict();   // course : deux créations simultanées, la base tranche
        }
        riskProfiles.save(new RiskProfile(req.customerId()));
        outbox.write("customer.created", Map.of(
                "customer_id", req.customerId(),
                "created_by", actor));
        return customer;
    }

    @Transactional(readOnly = true)
    public Customer get(String customerId) {
        if (!ID_FORMAT.matcher(customerId).matches()) {
            throw notFound();
        }
        return customers.findById(customerId).orElseThrow(CustomerService::notFound);
    }

    @Transactional
    public Customer update(String customerId, CustomerUpdateRequest req, String actor) {
        Customer customer = get(customerId);

        List<String> changed = new ArrayList<>();
        String newName = req.fullName().strip();
        if (!customer.getFullName().equals(newName)) changed.add("full_name");
        if (!customer.getCountry().equals(req.country())) changed.add("country");
        if (customer.getSegment() != req.segment()) changed.add("segment");
        if (customer.getStatus() != req.status()) changed.add("status");

        if (changed.isEmpty()) {
            return customer;   // rien n'a changé : pas d'écriture, pas d'événement
        }
        customer.update(newName, req.country(), req.segment(), req.status());
        outbox.write("customer.updated", Map.of(
                "customer_id", customerId,
                "changed_fields", changed,
                "updated_by", actor));
        return customer;
    }

    @Transactional(readOnly = true)
    public CustomerPage list(int page, int size, RiskLevel riskLevel) {
        if (page < 0 || size < 1 || size > 100) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid page or size");
        }
        PageRequest pageable = PageRequest.of(page, size);
        Page<Customer> result = (riskLevel == null)
                ? customers.findAllByOrderByCreatedAtDesc(pageable)
                : customers.findByRiskLevel(riskLevel, pageable);
        return new CustomerPage(result.getContent().stream().map(CustomerDto::from).toList(),
                page, size, result.getTotalElements());
    }

    @Transactional(readOnly = true)
    public RiskProfile riskProfile(String customerId) {
        get(customerId);
        return riskProfiles.findById(customerId).orElseThrow(CustomerService::notFound);
    }

    private static ResponseStatusException notFound() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "Customer not found");
    }

    private static ResponseStatusException conflict() {
        return new ResponseStatusException(HttpStatus.CONFLICT, "Customer already exists");
    }
}
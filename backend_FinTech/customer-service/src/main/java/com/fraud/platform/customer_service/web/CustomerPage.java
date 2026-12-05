package com.fraud.platform.customer_service.web;

import java.util.List;

public record CustomerPage(List<CustomerDto> content, int page, int size, long totalElements) {}
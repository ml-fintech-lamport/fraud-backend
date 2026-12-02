package com.fraud.platform.auth_service.web;

import java.util.List;

public record UsersPage(List<UserResponse> items, int page, int size, long total) {
}
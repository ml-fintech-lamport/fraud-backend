package com.fraud.platform.customer_service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class AccessControlTest extends AbstractApiTest {

    @BeforeEach
    void seedOneCustomer() {
        seed("C-1");
    }

    @ParameterizedTest(name = "{0} {1} {2} -> {3}")
    @CsvSource(delimiter = '|', textBlock = """
            ADMIN   | POST   | /api/v1/customers                   | 201
            ANALYST | POST   | /api/v1/customers                   | 403
            SERVICE | POST   | /api/v1/customers                   | 403
            SYSTEM  | POST   | /api/v1/customers                   | 403
            ADMIN   | PUT    | /api/v1/customers/C-1               | 200
            ANALYST | PUT    | /api/v1/customers/C-1               | 403
            SERVICE | PUT    | /api/v1/customers/C-1               | 403
            ADMIN   | GET    | /api/v1/customers                   | 200
            ANALYST | GET    | /api/v1/customers                   | 200
            SERVICE | GET    | /api/v1/customers                   | 403
            SYSTEM  | GET    | /api/v1/customers                   | 403
            ADMIN   | GET    | /api/v1/customers/C-1               | 200
            ANALYST | GET    | /api/v1/customers/C-1               | 200
            SERVICE | GET    | /api/v1/customers/C-1               | 200
            SYSTEM  | GET    | /api/v1/customers/C-1               | 403
            ADMIN   | GET    | /api/v1/customers/C-1/risk-profile  | 200
            ANALYST | GET    | /api/v1/customers/C-1/risk-profile  | 200
            SERVICE | GET    | /api/v1/customers/C-1/risk-profile  | 403
            ADMIN   | DELETE | /api/v1/customers/C-1               | 403
            ANALYST | DELETE | /api/v1/customers/C-1               | 403
            SERVICE | DELETE | /api/v1/customers/C-1               | 403
            ADMIN   | GET    | /api/v1/unknown                     | 403
            """)
    void each_role_gets_exactly_the_access_it_should(String role, String method, String path, int expected)
            throws Exception {
        MockHttpServletRequestBuilder req = request(HttpMethod.valueOf(method), path).with(as(role));
        addBody(req, method);
        mvc.perform(req).andExpect(status().is(expected));
    }

    @ParameterizedTest(name = "sans jeton : {0} {1} -> 401")
    @CsvSource(delimiter = '|', textBlock = """
            GET    | /api/v1/customers
            GET    | /api/v1/customers/C-1
            GET    | /api/v1/customers/C-1/risk-profile
            POST   | /api/v1/customers
            PUT    | /api/v1/customers/C-1
            DELETE | /api/v1/customers/C-1
            GET    | /api/v1/unknown
            """)
    void no_token_means_401_everywhere(String method, String path) throws Exception {
        MockHttpServletRequestBuilder req = request(HttpMethod.valueOf(method), path);
        addBody(req, method);
        mvc.perform(req).andExpect(status().isUnauthorized());
    }

    private static void addBody(MockHttpServletRequestBuilder req, String method) {
        if (method.equals("POST")) {
            req.contentType(MediaType.APPLICATION_JSON).content(newBody("C-9", "Nouvelle Cliente", "MA", "RETAIL"));
        } else if (method.equals("PUT")) {
            req.contentType(MediaType.APPLICATION_JSON).content(updateBody("Seed C-1", "MA", "RETAIL", "ACTIVE"));
        }
    }
}
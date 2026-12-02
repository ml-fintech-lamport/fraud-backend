package com.fraud.platform.auth_service.web;

import com.fraud.platform.auth_service.TestSigningKeys;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@Testcontainers
@AutoConfigureMockMvc
@SpringBootTest(properties = {
        "BOOTSTRAP_SYSTEM_PASSWORD=system-test-password-1",
        "BOOTSTRAP_ANALYST_PASSWORD=analyst-test-password-1",
        "BOOTSTRAP_ADMIN_PASSWORD=admin-test-password-1",
        "BOOTSTRAP_SERVICE_TRANSACTION_PASSWORD=service-test-secret-123456",
})
class ServiceTokenApiTest extends TestSigningKeys {

    private static final String CLIENT_ID = "transaction-service@service.internal";
    private static final String SECRET = "service-test-secret-123456";

    @Container
    @ServiceConnection
    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:16");

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;

    private org.springframework.test.web.servlet.ResultActions serviceToken(String id, String secret) throws Exception {
        return mvc.perform(post("/internal/auth/service-token")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"clientId\":\"" + id + "\",\"clientSecret\":\"" + secret + "\"}"));
    }

    @Test
    void serviceGetsATokenThatIsValidButNotAdmin() throws Exception {
        String body = serviceToken(CLIENT_ID, SECRET)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tokenType").value("Bearer"))
                .andReturn().getResponse().getContentAsString();
        JsonNode json = mapper.readTree(body);
        String token = json.get("accessToken").asText();

        // 403 (et pas 401) : le badge est valide, mais le rôle SERVICE n'ouvre pas les routes ADMIN
        mvc.perform(get("/api/v1/auth/users").header("Authorization", "Bearer " + token))
                .andExpect(status().isForbidden());
    }

    @Test
    void wrongSecretIsRefused() throws Exception {
        serviceToken(CLIENT_ID, "this-is-not-the-right-secret-1").andExpect(status().isUnauthorized());
    }

    @Test
    void aHumanCannotGetAServiceToken() throws Exception {
        serviceToken("analyst1@bank.internal", "analyst-test-password-1").andExpect(status().isUnauthorized());
    }

    @Test
    void aServiceAccountCannotUseTheHumanLogin() throws Exception {
        mvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + CLIENT_ID + "\",\"password\":\"" + SECRET + "\"}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void adminCannotCreateAServiceAccountThroughTheApi() throws Exception {
        String loginBody = mvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"admin@bank.internal\",\"password\":\"admin-test-password-1\"}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String admin = mapper.readTree(loginBody).get("accessToken").asText();

        mvc.perform(post("/api/v1/auth/users")
                        .header("Authorization", "Bearer " + admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"evil@service.internal\",\"password\":\"a-long-password-1\",\"role\":\"SERVICE\"}"))
                .andExpect(status().isBadRequest());
    }
}
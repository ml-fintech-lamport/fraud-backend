package com.fraud.platform.auth_service.web;

import com.fraud.platform.auth_service.TestSigningKeys;

import com.fraud.platform.auth_service.user.UserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@Testcontainers
@AutoConfigureMockMvc
@SpringBootTest(properties = {
        "BOOTSTRAP_SYSTEM_PASSWORD=system-test-password-1",
        "BOOTSTRAP_ANALYST_PASSWORD=analyst-test-password-1",
        "BOOTSTRAP_ADMIN_PASSWORD=admin-test-password-1",
})
class UserManagementApiTest extends TestSigningKeys {

    @Container
    @ServiceConnection
    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:16");

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;
    @Autowired UserRepository users;

    private JsonNode login(String email, String password) throws Exception {
        String body = mvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\",\"password\":\"" + password + "\"}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return mapper.readTree(body);
    }

    private String adminToken() throws Exception {
        return login("admin@bank.internal", "admin-test-password-1").get("accessToken").asText();
    }

    private ResultActions createUser(String token, String email, String password, String role) throws Exception {
        var request = post("/api/v1/auth/users")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"" + email + "\",\"password\":\"" + password
                        + "\",\"role\":\"" + role + "\"}");
        if (token != null) {
            request = request.header("Authorization", "Bearer " + token);
        }
        return mvc.perform(request);
    }

    @Test
    void adminCreatesAUserWhoCanThenLogIn() throws Exception {
        createUser(adminToken(), "new.analyst@bank.internal", "a-long-password-1", "ANALYST")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.email").value("new.analyst@bank.internal"))
                .andExpect(jsonPath("$.role").value("ANALYST"))
                .andExpect(jsonPath("$.passwordHash").doesNotExist());

        login("new.analyst@bank.internal", "a-long-password-1");
    }

    @Test
    void analystCannotCreateUsers() throws Exception {
        String token = login("analyst1@bank.internal", "analyst-test-password-1").get("accessToken").asText();
        createUser(token, "x.y@bank.internal", "a-long-password-1", "ANALYST")
                .andExpect(status().isForbidden());
    }

    @Test
    void noTokenMeansUnauthorized() throws Exception {
        createUser(null, "x.z@bank.internal", "a-long-password-1", "ANALYST")
                .andExpect(status().isUnauthorized());
    }

    @Test
    void tamperedTokenIsRefused() throws Exception {
        String token = adminToken();
        String tampered = token.substring(0, token.length() - 4) + "AAAA";
        createUser(tampered, "t.t@bank.internal", "a-long-password-1", "ANALYST")
                .andExpect(status().isUnauthorized());
    }

    @Test
    void weakPasswordsAreRefused() throws Exception {
        String admin = adminToken();
        createUser(admin, "weak1@bank.internal", "short", "ANALYST")
                .andExpect(status().isBadRequest());
        createUser(admin, "weak.name@bank.internal", "xx-weak.name-2026", "ANALYST")
                .andExpect(status().isBadRequest());
    }

    @Test
    void duplicateEmailGivesConflict() throws Exception {
        String admin = adminToken();
        createUser(admin, "dup@bank.internal", "a-long-password-1", "ANALYST").andExpect(status().isCreated());
        createUser(admin, "dup@bank.internal", "a-long-password-1", "ANALYST").andExpect(status().isConflict());
    }

    @Test
    void adminCannotDisableHisOwnAccount() throws Exception {
        Long adminId = users.findByEmail("admin@bank.internal").orElseThrow().getId();
        mvc.perform(patch("/api/v1/auth/users/" + adminId + "/status")
                        .header("Authorization", "Bearer " + adminToken())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"active\":false}"))
                .andExpect(status().isConflict());
    }

    @Test
    void disablingAUserBlocksLoginAndRefresh() throws Exception {
        String admin = adminToken();
        String body = createUser(admin, "to.disable@bank.internal", "a-long-password-1", "ANALYST")
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        long id = mapper.readTree(body).get("id").asLong();
        String refreshToken = login("to.disable@bank.internal", "a-long-password-1")
                .get("refreshToken").asText();

        mvc.perform(patch("/api/v1/auth/users/" + id + "/status")
                        .header("Authorization", "Bearer " + admin)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"active\":false}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.active").value(false));

        mvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"to.disable@bank.internal\",\"password\":\"a-long-password-1\"}"))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/api/v1/auth/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"refreshToken\":\"" + refreshToken + "\"}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void logoutRevokesTheRefreshToken() throws Exception {
        JsonNode tokens = login("analyst2@bank.internal", "analyst-test-password-1");
        String access = tokens.get("accessToken").asText();
        String refresh = tokens.get("refreshToken").asText();

        mvc.perform(post("/api/v1/auth/logout")
                        .header("Authorization", "Bearer " + access)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"refreshToken\":\"" + refresh + "\"}"))
                .andExpect(status().isNoContent());

        mvc.perform(post("/api/v1/auth/refresh")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"refreshToken\":\"" + refresh + "\"}"))
                .andExpect(status().isUnauthorized());
    }
}
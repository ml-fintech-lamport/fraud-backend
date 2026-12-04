package com.fraud.platform.auth_service.web;

import com.fraud.platform.auth_service.TestSigningKeys;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import com.fraud.platform.auth_service.token.RefreshTokenRepository;
import com.fraud.platform.auth_service.token.RefreshTokenService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@Testcontainers
@AutoConfigureMockMvc
@SpringBootTest(properties = {
        "BOOTSTRAP_SYSTEM_PASSWORD=system-test-password-1",
        "BOOTSTRAP_ANALYST_PASSWORD=analyst-test-password-1",
        "BOOTSTRAP_ADMIN_PASSWORD=admin-test-password-1",
})
class RefreshApiTest extends TestSigningKeys {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16");

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;
    @Autowired RefreshTokenRepository tokens;

    private JsonNode loginAs(String email, String password) throws Exception {
        String body = mvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"" + email + "\",\"password\":\"" + password + "\"}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return mapper.readTree(body);
    }

    private ResultActions refresh(String refreshToken) throws Exception {
        return mvc.perform(post("/api/v1/auth/refresh")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"refreshToken\":\"" + refreshToken + "\"}"));
    }

    @Test
    void refreshRotatesTheTokenAndReplayKillsTheWholeFamily() throws Exception {
        String first = loginAs("analyst1@bank.internal", "analyst-test-password-1")
                .get("refreshToken").asText();
        assertThat(first).isNotBlank();

        String body = refresh(first).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        JsonNode renewed = mapper.readTree(body);
        String second = renewed.get("refreshToken").asText();
        assertThat(second).isNotBlank().isNotEqualTo(first);
        assertThat(renewed.get("accessToken").asText()).isNotBlank();

        refresh(first).andExpect(status().isUnauthorized());   // rejeu de l'ancien jeton
        refresh(second).andExpect(status().isUnauthorized());  // toute la famille est révoquée
    }

    @Test
    void unknownTokenIsRefused() throws Exception {
        refresh("this-token-does-not-exist").andExpect(status().isUnauthorized());
    }

    @Test
    void onlyTheHashIsStoredNeverTheToken() throws Exception {
        String raw = loginAs("analyst2@bank.internal", "analyst-test-password-1")
                .get("refreshToken").asText();

        assertThat(tokens.findByTokenHash(raw)).isEmpty();
        assertThat(tokens.findByTokenHash(RefreshTokenService.hash(raw))).isPresent();
    }

    @Test
    void sameTokenUsedTwiceAtTheSameTimeHasExactlyOneWinner() throws Exception {
        String raw = loginAs("system@bank.internal", "system-test-password-1")
                .get("refreshToken").asText();

        ExecutorService pool = Executors.newFixedThreadPool(8);
        List<Future<Integer>> results = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            Callable<Integer> call = () -> refresh(raw).andReturn().getResponse().getStatus();
            results.add(pool.submit(call));
        }
        int successes = 0;
        for (Future<Integer> f : results) {
            if (f.get() == 200) {
                successes++;
            }
        }
        pool.shutdown();

        assertThat(successes).isEqualTo(1);
    }
}
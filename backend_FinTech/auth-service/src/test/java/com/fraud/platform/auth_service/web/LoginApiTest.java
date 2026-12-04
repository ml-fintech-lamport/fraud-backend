package com.fraud.platform.auth_service.web;

import com.fraud.platform.auth_service.TestSigningKeys;

import tools.jackson.databind.ObjectMapper;
import com.nimbusds.jose.crypto.RSASSAVerifier;
import com.nimbusds.jwt.SignedJWT;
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

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasKey;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.emptyOrNullString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@Testcontainers
@AutoConfigureMockMvc
@SpringBootTest(properties = {
        "BOOTSTRAP_SYSTEM_PASSWORD=system-test-password-1",
        "BOOTSTRAP_ANALYST_PASSWORD=analyst-test-password-1",
        "BOOTSTRAP_ADMIN_PASSWORD=admin-test-password-1",
})
class LoginApiTest extends TestSigningKeys {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16");

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;

    private ResultActions login(String body) throws Exception {
        return mvc.perform(post("/api/v1/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body));
    }

    private static RSAPublicKey loadPublicKey(String file) throws Exception {
        String pem = Files.readString(Path.of(file))
                .replace("-----BEGIN PUBLIC KEY-----", "")
                .replace("-----END PUBLIC KEY-----", "")
                .replaceAll("\\s", "");
        return (RSAPublicKey) KeyFactory.getInstance("RSA")
                .generatePublic(new X509EncodedKeySpec(Base64.getDecoder().decode(pem)));
    }

    @Test
    void goodLoginReturnsATokenSignedWithOurKey() throws Exception {
        String json = login("{\"email\":\"admin@bank.internal\",\"password\":\"admin-test-password-1\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tokenType").value("Bearer"))
                .andExpect(jsonPath("$.expiresIn").value(900))
                .andExpect(jsonPath("$.role").value("ADMIN"))
                .andExpect(jsonPath("$", hasKey("refreshToken")))
                .andReturn().getResponse().getContentAsString();

        SignedJWT jwt = SignedJWT.parse(mapper.readTree(json).get("accessToken").asText());

        assertThat(jwt.verify(new RSASSAVerifier(loadPublicKey(PUBLIC_KEY.toString())))).isTrue();
        assertThat(jwt.getHeader().getKeyID()).isEqualTo("k1");
        assertThat(jwt.getJWTClaimsSet().getIssuer()).isEqualTo("fraud-auth");
        assertThat(jwt.getJWTClaimsSet().getAudience()).containsExactly("fraud-platform");
        assertThat(jwt.getJWTClaimsSet().getStringClaim("role")).isEqualTo("ADMIN");
        assertThat(jwt.getJWTClaimsSet().getExpirationTime().getTime()
                - jwt.getJWTClaimsSet().getIssueTime().getTime()).isEqualTo(15 * 60 * 1000L);
    }

    @Test
    void wrongPasswordGivesAContractError() throws Exception {
        login("{\"email\":\"analyst1@bank.internal\",\"password\":\"wrong-password\"}")
                .andExpect(status().isUnauthorized())
                .andExpect(header().exists("X-Trace-Id"))
                .andExpect(jsonPath("$.status").value(401))
                .andExpect(jsonPath("$.error").value("UNAUTHORIZED"))
                .andExpect(jsonPath("$.path").value("/api/v1/auth/login"))
                .andExpect(jsonPath("$.traceId", not(emptyOrNullString())))
                .andExpect(jsonPath("$.timestamp", not(emptyOrNullString())));
    }

    @Test
    void unknownEmailGivesTheSameMessageAsAWrongPassword() throws Exception {
        login("{\"email\":\"nobody@bank.internal\",\"password\":\"whatever-password\"}")
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.message").value("Invalid credentials"));
        login("{\"email\":\"analyst1@bank.internal\",\"password\":\"another-wrong\"}")
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.message").value("Invalid credentials"));
    }

    @Test
    void invalidBodyListsTheFaultyFields() throws Exception {
        login("{\"email\":\"not-an-email\"}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.details", hasItem("password: must not be blank")));
    }

    @Test
    void unknownPropertiesAreRefused() throws Exception {
        login("{\"email\":\"admin@bank.internal\",\"password\":\"admin-test-password-1\",\"role\":\"ADMIN\"}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("VALIDATION_ERROR"));
    }

    @Test
    void theTraceIdSentByTheCallerIsReturned() throws Exception {
        mvc.perform(post("/api/v1/auth/login")
                        .header("X-Trace-Id", "my-trace-123")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"nobody@bank.internal\",\"password\":\"whatever-password\"}"))
                .andExpect(header().string("X-Trace-Id", "my-trace-123"))
                .andExpect(jsonPath("$.traceId").value("my-trace-123"));
    }

    @Test
    void aProtectedRouteWithoutTokenIsRefusedAsJson() throws Exception {
        mvc.perform(get("/api/v1/auth/users"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("UNAUTHORIZED"))
                .andExpect(jsonPath("$.path").value("/api/v1/auth/users"));
    }
}
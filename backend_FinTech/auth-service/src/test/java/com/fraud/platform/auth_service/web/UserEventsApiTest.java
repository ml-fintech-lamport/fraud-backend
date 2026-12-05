package com.fraud.platform.auth_service.web;

import com.fraud.platform.auth_service.TestSigningKeys;

import com.fraud.platform.auth_service.outbox.OutboxEventRepository;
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

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@Testcontainers
@AutoConfigureMockMvc
@SpringBootTest(properties = {
        "BOOTSTRAP_SYSTEM_PASSWORD=system-test-password-1",
        "BOOTSTRAP_ANALYST_PASSWORD=analyst-test-password-1",
        "BOOTSTRAP_ADMIN_PASSWORD=admin-test-password-1",
})
class UserEventsApiTest extends TestSigningKeys {

    @Container
    @ServiceConnection
    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:16");

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;
    @Autowired OutboxEventRepository outbox;

    private String adminToken() throws Exception {
        String body = mvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"admin@bank.internal\",\"password\":\"admin-test-password-1\"}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return mapper.readTree(body).get("accessToken").asText();
    }

    private ResultActions createUser(String admin, String email, String password) throws Exception {
        return mvc.perform(post("/api/v1/auth/users")
                .header("Authorization", "Bearer " + admin)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"" + email + "\",\"password\":\"" + password + "\",\"role\":\"ANALYST\"}"));
    }

    private long createAndGetId(String admin, String email) throws Exception {
        String body = createUser(admin, email, "a-long-password-1")
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return mapper.readTree(body).get("id").asLong();
    }

    private List<JsonNode> events(String type) {
        return outbox.findAll().stream()
                .filter(e -> e.getRoutingKey().equals(type))
                .map(e -> mapper.readTree(e.getBody()))
                .toList();
    }

    private List<JsonNode> eventsFor(String type, long userId) {
        return events(type).stream()
                .filter(e -> e.get("payload").get("user_id").asLong() == userId)
                .toList();
    }

    @Test
    void creatingAUserWritesAUserCreatedEventInTheContractFormat() throws Exception {
        long id = createAndGetId(adminToken(), "evt.created@bank.internal");

        List<JsonNode> found = eventsFor("user.created", id);
        assertThat(found).hasSize(1);
        JsonNode event = found.get(0);
        assertThat(event.get("type").asText()).isEqualTo("user.created");
        assertThat(event.get("schema_version").asInt()).isEqualTo(1);
        assertThat(event.get("event_id").asText()).isNotBlank();
        assertThat(event.get("trace_id").asText()).isNotBlank();
        assertThat(event.get("payload").has("email")).isFalse();
        assertThat(event.get("payload").get("role").asText()).isEqualTo("ANALYST");
        assertThat(event.get("payload").get("created_by").asText()).matches("[0-9]+");
    }

    @Test
    void bootstrapAccountsAreAnnouncedWithSystemAsAuthor() {
        List<JsonNode> created = events("user.created");
        assertThat(created).anySatisfy(e -> {
            assertThat(e.get("payload").has("email")).isFalse();
            assertThat(e.get("payload").get("role").asText()).isEqualTo("ADMIN");
            assertThat(e.get("payload").get("created_by").asText()).isEqualTo("system");
        });
    }

    @Test
    void disablingAUserWritesOneStatusEventAndTheSecondCallWritesNothing() throws Exception {
        String admin = adminToken();
        long id = createAndGetId(admin, "evt.disable@bank.internal");

        for (int i = 0; i < 2; i++) {
            mvc.perform(patch("/api/v1/auth/users/" + id + "/status")
                            .header("Authorization", "Bearer " + admin)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"active\":false}"))
                    .andExpect(status().isOk());
        }

        List<JsonNode> found = eventsFor("user.status_changed", id);
        assertThat(found).hasSize(1);
        assertThat(found.get(0).get("payload").get("old_active").asBoolean()).isTrue();
        assertThat(found.get(0).get("payload").get("new_active").asBoolean()).isFalse();
        assertThat(found.get(0).get("payload").get("changed_by").asText()).matches("[0-9]+");
    }

    @Test
    void fiveWrongPasswordsLockTheAccountAndWriteOneLockedEvent() throws Exception {
        long id = createAndGetId(adminToken(), "evt.lock@bank.internal");

        for (int i = 0; i < 5; i++) {
            mvc.perform(post("/api/v1/auth/login")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"email\":\"evt.lock@bank.internal\",\"password\":\"wrong-password-x\"}"))
                    .andExpect(status().isUnauthorized());
        }

        List<JsonNode> found = eventsFor("user.locked", id);
        assertThat(found).hasSize(1);
        assertThat(found.get(0).get("payload").get("failed_attempts").asInt()).isEqualTo(5);
        assertThat(found.get(0).get("payload").get("locked_until").asText()).isNotBlank();
    }

    @Test
    void aRefusedCreationLeavesNoEventBehind() throws Exception {
        String admin = adminToken();
        long before = outbox.count();

        createUser(admin, "evt.weak@bank.internal", "short").andExpect(status().isBadRequest());

        assertThat(outbox.count()).isEqualTo(before);
    }
}
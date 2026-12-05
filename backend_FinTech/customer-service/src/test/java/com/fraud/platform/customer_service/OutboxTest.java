package com.fraud.platform.customer_service;

import com.fraud.platform.customer_service.outbox.OutboxWriter;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.transaction.IllegalTransactionStateException;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class OutboxTest extends AbstractApiTest {

    @Autowired OutboxWriter writer;

    private List<String> envelopes() {
        return jdbc.sql("SELECT payload FROM outbox_events ORDER BY occurred_at")
                .query(String.class).list();
    }

    @Test
    void creating_a_customer_records_one_event_that_respects_the_contract() throws Exception {
        mvc.perform(post(URL).with(as("ADMIN")).contentType(MediaType.APPLICATION_JSON)
                        .content(newBody("C-50", "Amina El Idrissi", "MA", "RETAIL")))
                .andExpect(status().isCreated());

        List<String> all = envelopes();
        assertThat(all).hasSize(1);
        String envelope = all.get(0);

        String type = JsonPath.read(envelope, "$.type");
        Integer version = JsonPath.read(envelope, "$.schema_version");
        String eventId = JsonPath.read(envelope, "$.event_id");
        String occurredAt = JsonPath.read(envelope, "$.occurred_at");
        String traceId = JsonPath.read(envelope, "$.trace_id");
        Map<String, Object> payload = JsonPath.read(envelope, "$.payload");

        assertThat(type).isEqualTo("customer.created");
        assertThat(version).isEqualTo(1);
        assertThat(UUID.fromString(eventId)).isNotNull();
        assertThat(Instant.parse(occurredAt)).isNotNull();
        assertThat(traceId).isNotBlank();
        // exactement les champs du contrat, rien d'autre
        assertThat(payload).containsOnlyKeys("customer_id", "created_by");
        assertThat(payload).containsEntry("customer_id", "C-50")
                .containsEntry("created_by", "42");
        // minimisation : aucune donnée personnelle dans l'événement
        assertThat(envelope).doesNotContain("Amina").doesNotContain("Idrissi");

        UUID storedId = jdbc.sql("SELECT id FROM outbox_events").query(UUID.class).single();
        assertThat(storedId.toString()).isEqualTo(eventId);
    }

    @Test
    void a_real_update_records_only_the_names_of_the_changed_fields() throws Exception {
        seed("C-51");

        mvc.perform(put(URL + "/C-51").with(as("ADMIN")).contentType(MediaType.APPLICATION_JSON)
                        .content(updateBody("Seed C-51", "MA", "RETAIL", "SUSPENDED")))
                .andExpect(status().isOk());

        List<String> all = envelopes();
        assertThat(all).hasSize(1);
        String type = JsonPath.read(all.get(0), "$.type");
        List<String> changed = JsonPath.read(all.get(0), "$.payload.changed_fields");
        Map<String, Object> payload = JsonPath.read(all.get(0), "$.payload");

        assertThat(type).isEqualTo("customer.updated");
        assertThat(changed).containsExactly("status");
        assertThat(payload).containsOnlyKeys("customer_id", "changed_fields", "updated_by");
        assertThat(all.get(0)).doesNotContain("SUSPENDED");   // les noms, jamais les valeurs
    }

    @Test
    void an_update_that_changes_nothing_records_no_event() throws Exception {
        seed("C-52");

        mvc.perform(put(URL + "/C-52").with(as("ADMIN")).contentType(MediaType.APPLICATION_JSON)
                        .content(updateBody("Seed C-52", "MA", "RETAIL", "ACTIVE")))
                .andExpect(status().isOk());

        assertThat(envelopes()).isEmpty();
    }

    @Test
    void a_failed_operation_leaves_no_event_behind() throws Exception {
        mvc.perform(post(URL).with(as("ADMIN")).contentType(MediaType.APPLICATION_JSON)
                        .content(newBody("C-53", "Premier", "MA", "RETAIL")))
                .andExpect(status().isCreated());

        // doublon : 409, et l'événement de cette tentative ne doit pas exister
        mvc.perform(post(URL).with(as("ADMIN")).contentType(MediaType.APPLICATION_JSON)
                        .content(newBody("C-53", "Doublon", "FR", "PREMIUM")))
                .andExpect(status().isConflict());
        // entrée invalide : 400, aucun événement non plus
        mvc.perform(post(URL).with(as("ADMIN")).contentType(MediaType.APPLICATION_JSON)
                        .content(newBody("C-54", "Invalide", "maroc", "RETAIL")))
                .andExpect(status().isBadRequest());

        assertThat(envelopes()).hasSize(1);   // seulement la création réussie
    }

    @Test
    void writing_an_event_outside_a_transaction_is_refused() {
        assertThatThrownBy(() -> writer.write("customer.created",
                Map.of("customer_id", "C-1", "created_by", "x@test.internal")))
                .isInstanceOf(IllegalTransactionStateException.class);
        assertThat(envelopes()).isEmpty();
    }

    @Test
    void the_database_refuses_events_that_are_not_customer_events() {
        assertThatThrownBy(() -> jdbc.sql("""
                INSERT INTO outbox_events (id, event_type, payload, occurred_at)
                VALUES (gen_random_uuid(), 'transaction.blocked', '{}', now())
                """).update())
                .hasMessageContaining("outbox_type_customer_only");
    }
}
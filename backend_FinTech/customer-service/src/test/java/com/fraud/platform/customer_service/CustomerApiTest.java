package com.fraud.platform.customer_service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.http.MediaType;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class CustomerApiTest extends AbstractApiTest {

    // ---------- création ----------

    @Test
    void admin_creates_a_customer_and_gets_a_default_risk_profile() throws Exception {
        mvc.perform(post(URL).with(as("ADMIN")).contentType(MediaType.APPLICATION_JSON)
                        .content(newBody("C-4521", "Amina El Idrissi", "MA", "RETAIL")))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.customerId").value("C-4521"))
                .andExpect(jsonPath("$.status").value("ACTIVE"));

        mvc.perform(get(URL + "/C-4521/risk-profile").with(as("ANALYST")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.riskLevel").value("LOW"))
                .andExpect(jsonPath("$.transactionCount").value(0))
                .andExpect(jsonPath("$.alertCount").value(0));
    }

    @Test
    void creating_the_same_id_twice_returns_409_and_never_overwrites() throws Exception {
        mvc.perform(post(URL).with(as("ADMIN")).contentType(MediaType.APPLICATION_JSON)
                        .content(newBody("C-7", "Nom Original", "MA", "RETAIL")))
                .andExpect(status().isCreated());

        mvc.perform(post(URL).with(as("ADMIN")).contentType(MediaType.APPLICATION_JSON)
                        .content(newBody("C-7", "Nom Ecrase", "FR", "PREMIUM")))
                .andExpect(status().isConflict());

        // la fiche d'origine est intacte : pas d'écrasement silencieux
        assertThat(customers.findById("C-7")).get()
                .extracting("fullName", "country")
                .containsExactly("Nom Original", "MA");
    }

    @ParameterizedTest(name = "{0} -> 400")
    @CsvSource(delimiter = '|', textBlock = """
            pays en toutes lettres        | C-10          | Amina                      | maroc | RETAIL
            pays en minuscules            | C-11          | Amina                      | ma    | RETAIL
            identifiant sans prefixe      | 4521          | Amina                      | MA    | RETAIL
            identifiant trop long         | C-12345678901 | Amina                      | MA    | RETAIL
            segment inconnu               | C-12          | Amina                      | MA    | VIP
            balise HTML dans le nom       | C-13          | <script>alert(1)</script>  | MA    | RETAIL
            saut de ligne dans le nom     | C-14          | Amina\\nEl                 | MA    | RETAIL
            """)
    void invalid_input_is_rejected_and_nothing_is_stored(String label, String id, String name,
                                                         String country, String segment) throws Exception {
        mvc.perform(post(URL).with(as("ADMIN")).contentType(MediaType.APPLICATION_JSON)
                        .content(newBody(id, name, country, segment)))
                .andExpect(status().isBadRequest());

        assertThat(customers.count()).isZero();
    }

    // ---------- lecture ----------

    @Test
    void unknown_customer_returns_404() throws Exception {
        mvc.perform(get(URL + "/C-9999").with(as("ADMIN"))).andExpect(status().isNotFound());
    }

    @Test
    void malformed_id_returns_404_not_a_server_error() throws Exception {
        mvc.perform(get(URL + "/{id}", "C-abc").with(as("ADMIN")))
                .andExpect(status().isNotFound());
        mvc.perform(get(URL + "/{id}", "C-1' OR '1'='1").with(as("ADMIN")))
                .andExpect(status().isNotFound());
    }

    @Test
    void double_encoded_url_is_blocked_by_the_firewall() throws Exception {
        mvc.perform(get(URL + "/C-1%2520OR").with(as("ADMIN")))
                .andExpect(status().isBadRequest());
    }

    // ---------- mise à jour ----------

    @Test
    void update_changes_the_status() throws Exception {
        seed("C-20");
        mvc.perform(put(URL + "/C-20").with(as("ADMIN")).contentType(MediaType.APPLICATION_JSON)
                        .content(updateBody("Seed C-20", "MA", "RETAIL", "SUSPENDED")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUSPENDED"));
    }

    @Test
    void update_of_an_unknown_customer_returns_404() throws Exception {
        mvc.perform(put(URL + "/C-404").with(as("ADMIN")).contentType(MediaType.APPLICATION_JSON)
                        .content(updateBody("X", "MA", "RETAIL", "ACTIVE")))
                .andExpect(status().isNotFound());
    }

    @Test
    void identical_update_writes_nothing_but_a_real_change_does() throws Exception {
        seed("C-21");
        var before = customers.findById("C-21").orElseThrow().getUpdatedAt();

        mvc.perform(put(URL + "/C-21").with(as("ADMIN")).contentType(MediaType.APPLICATION_JSON)
                        .content(updateBody("Seed C-21", "MA", "RETAIL", "ACTIVE")))
                .andExpect(status().isOk());
        assertThat(customers.findById("C-21").orElseThrow().getUpdatedAt()).isEqualTo(before);

        mvc.perform(put(URL + "/C-21").with(as("ADMIN")).contentType(MediaType.APPLICATION_JSON)
                        .content(updateBody("Seed C-21", "FR", "RETAIL", "ACTIVE")))
                .andExpect(status().isOk());
        assertThat(customers.findById("C-21").orElseThrow().getUpdatedAt()).isAfter(before);
    }

    // ---------- liste et pagination ----------

    @Test
    void list_is_paginated_and_newest_first() throws Exception {
        seed("C-30");
        Thread.sleep(5);
        seed("C-31");
        Thread.sleep(5);
        seed("C-32");

        mvc.perform(get(URL).param("size", "2").with(as("ANALYST")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(2))
                .andExpect(jsonPath("$.totalElements").value(3))
                .andExpect(jsonPath("$.content[0].customerId").value("C-32"));
    }

    @Test
    void list_can_be_filtered_by_risk_level() throws Exception {
        seed("C-40");
        seed("C-41");

        mvc.perform(get(URL).param("riskLevel", "LOW").with(as("ANALYST")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totalElements").value(2));
        mvc.perform(get(URL).param("riskLevel", "HIGH").with(as("ANALYST")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totalElements").value(0));
    }

    @ParameterizedTest(name = "page={0} size={1} riskLevel={2} -> 400")
    @CsvSource(delimiter = '|', textBlock = """
            0  | 101     | LOW
            0  | 0       | LOW
            -1 | 20      | LOW
            0  | 1000000 | LOW
            0  | 20      | EXTREME
            """)
    void abusive_list_parameters_are_rejected(String page, String size, String riskLevel) throws Exception {
        mvc.perform(get(URL).param("page", page).param("size", size).param("riskLevel", riskLevel)
                        .with(as("ANALYST")))
                .andExpect(status().isBadRequest());
    }
}
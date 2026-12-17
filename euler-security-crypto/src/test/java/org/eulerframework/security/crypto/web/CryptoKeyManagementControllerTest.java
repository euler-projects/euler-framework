/*
 * Copyright 2013-present the original author or authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.eulerframework.security.crypto.web;

import org.eulerframework.security.crypto.InMemoryKeyRepository;
import org.eulerframework.security.crypto.JweKeyProtector;
import org.eulerframework.security.crypto.KeyMaterialLoader;
import org.eulerframework.security.crypto.KeyStatus;
import org.eulerframework.security.crypto.jdbc.JdbcKeyManageService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class CryptoKeyManagementControllerTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private JdbcTemplate jdbcTemplate;
    private TransactionTemplate transactionTemplate;
    private byte[] masterM1;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
                "jdbc:h2:mem:crypto_web_test_" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1",
                "sa",
                "");
        new ResourceDatabasePopulator(
                new ClassPathResource("org/eulerframework/security/crypto/jdbc/crypto-key-schema.sql"))
                .execute(dataSource);

        this.jdbcTemplate = new JdbcTemplate(dataSource);
        this.transactionTemplate = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        this.masterM1 = KeyMaterialLoader.generateKey();

        JdbcKeyManageService manageService = new JdbcKeyManageService(
                this.jdbcTemplate,
                this.transactionTemplate,
                new JweKeyProtector("m1", this.masterM1));

        CryptoKeyManagementController controller = new CryptoKeyManagementController(manageService);
        this.mockMvc = MockMvcBuilders.standaloneSetup(controller).build();
    }

    @Test
    void crudLifecycleAndRewrapEndpointsWorkEndToEndWithCryptoKeyDto() throws Exception {
        // Generating a DISABLED key via POST is rejected -> 400 Bad Request
        this.mockMvc.perform(post("/admin/api/crypto/keys")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"alg\":\"A256GCM\",\"kid\":\"bad-disabled\",\"status\":\"DISABLED\"}"))
                .andExpect(status().isBadRequest());

        // Create k1 as ACTIVE + primary=true; verify DTO response never leaks material or audit timestamps
        MvcResult createK1Res = this.mockMvc.perform(post("/admin/api/crypto/keys")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"alg\":\"A256GCM\",\"kid\":\"k1\",\"primary\":true}"))
                .andExpect(status().isCreated())
                .andReturn();
        JsonNode k1Json = JSON.readTree(createK1Res.getResponse().getContentAsString());
        assertThat(k1Json.get("alg").asString()).isEqualTo("A256GCM");
        assertThat(k1Json.get("kid").asString()).isEqualTo("k1");
        assertThat(k1Json.get("status").asString()).isEqualTo("ACTIVE");
        assertThat(k1Json.get("primary").asBoolean()).isTrue();
        assertThat(k1Json.has("material")).isFalse();
        assertThat(k1Json.has("createdDate")).isFalse();
        assertThat(k1Json.has("modifiedDate")).isFalse();

        // Duplicate kid -> 409 Conflict
        this.mockMvc.perform(post("/admin/api/crypto/keys")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"alg\":\"A256GCM\",\"kid\":\"k1\"}"))
                .andExpect(status().isConflict());

        // Duplicate primary=true on creation -> 409 Conflict
        this.mockMvc.perform(post("/admin/api/crypto/keys")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"alg\":\"A256GCM\",\"kid\":\"k-other\",\"primary\":true}"))
                .andExpect(status().isConflict());

        // Deleting primary directly -> 409 Conflict
        this.mockMvc.perform(delete("/admin/api/crypto/keys/k1"))
                .andExpect(status().isConflict());

        // Create k2 with default A256GCM + ACTIVE + primary=false
        MvcResult createK2Res = this.mockMvc.perform(post("/admin/api/crypto/keys")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"kid\":\"k2\"}"))
                .andExpect(status().isCreated())
                .andReturn();
        JsonNode k2Json = JSON.readTree(createK2Res.getResponse().getContentAsString());
        assertThat(k2Json.get("alg").asString()).isEqualTo("A256GCM");
        assertThat(k2Json.get("kid").asString()).isEqualTo("k2");
        assertThat(k2Json.get("status").asString()).isEqualTo("ACTIVE");
        assertThat(k2Json.get("primary").asBoolean()).isFalse();

        // Promote k2 -> primary=true via PATCH /{kid}
        MvcResult promoteK2Res = this.mockMvc.perform(patch("/admin/api/crypto/keys/k2")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"primary\":true}"))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode promotedK2 = JSON.readTree(promoteK2Res.getResponse().getContentAsString());
        assertThat(promotedK2.get("status").asString()).isEqualTo("ACTIVE");
        assertThat(promotedK2.get("primary").asBoolean()).isTrue();

        // Verify k1 remained ACTIVE while primary became false via GET /{kid}
        MvcResult getK1Res = this.mockMvc.perform(get("/admin/api/crypto/keys/k1"))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode demotedK1 = JSON.readTree(getK1Res.getResponse().getContentAsString());
        assertThat(demotedK1.get("status").asString()).isEqualTo("ACTIVE");
        assertThat(demotedK1.get("primary").asBoolean()).isFalse();

        // PUT /{kid} requires status; omitting status -> 400 Bad Request
        this.mockMvc.perform(put("/admin/api/crypto/keys/k1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"primary\":false}"))
                .andExpect(status().isBadRequest());

        // Disable k1 via PUT /{kid} full-overwrite DTO
        MvcResult disableK1Res = this.mockMvc.perform(put("/admin/api/crypto/keys/k1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"DISABLED\",\"primary\":false}"))
                .andExpect(status().isOk())
                .andReturn();
        assertThat(JSON.readTree(disableK1Res.getResponse().getContentAsString()).get("status").asString())
                .isEqualTo("DISABLED");

        this.mockMvc.perform(delete("/admin/api/crypto/keys/k1"))
                .andExpect(status().isNoContent());

        this.mockMvc.perform(get("/admin/api/crypto/keys/k1"))
                .andExpect(status().isNotFound());

        // List remaining keys
        MvcResult listRes = this.mockMvc.perform(get("/admin/api/crypto/keys").param("alg", "A256GCM"))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode listJson = JSON.readTree(listRes.getResponse().getContentAsString());
        assertThat(listJson.size()).isEqualTo(1);
        assertThat(listJson.get(0).get("kid").asString()).isEqualTo("k2");

        // Explicit POST /rewrap after rotating KEK from m1 to m2
        byte[] masterM2 = KeyMaterialLoader.generateKey();
        JdbcKeyManageService rotatedService = new JdbcKeyManageService(
                this.jdbcTemplate,
                this.transactionTemplate,
                new JweKeyProtector(InMemoryKeyRepository.builder()
                        .addKey(JweKeyProtector.MASTER_KEY_ALGORITHM, "m1", this.masterM1, KeyStatus.ACTIVE, false)
                        .addKey(JweKeyProtector.MASTER_KEY_ALGORITHM, "m2", masterM2, KeyStatus.ACTIVE, true)
                        .build()));
        MockMvc rotatedMvc = MockMvcBuilders.standaloneSetup(new CryptoKeyManagementController(rotatedService)).build();

        MvcResult rewrapRes1 = rotatedMvc.perform(post("/admin/api/crypto/keys/rewrap"))
                .andExpect(status().isOk())
                .andReturn();
        assertThat(JSON.readTree(rewrapRes1.getResponse().getContentAsString()).get("rewrappedCount").asInt())
                .isEqualTo(1);

        MvcResult rewrapRes2 = rotatedMvc.perform(post("/admin/api/crypto/keys/rewrap"))
                .andExpect(status().isOk())
                .andReturn();
        assertThat(JSON.readTree(rewrapRes2.getResponse().getContentAsString()).get("rewrappedCount").asInt())
                .isZero();
    }
}

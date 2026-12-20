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
import org.eulerframework.security.crypto.JdbcKeyManageService;
import org.eulerframework.security.crypto.JweKeyProtector;
import org.eulerframework.security.crypto.KeyMaterialLoader;
import org.eulerframework.security.crypto.setting.SettingDataEncryptionManageService;
import org.eulerframework.setting.DefaultSettingService;
import org.eulerframework.setting.InMemorySettingStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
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
    private byte[] masterM1;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
                "jdbc:h2:mem:crypto_web_test_" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1",
                "sa",
                "");
        new ResourceDatabasePopulator(
                new ClassPathResource("org/eulerframework/security/crypto/crypto-key-schema.sql"))
                .execute(dataSource);

        this.jdbcTemplate = new JdbcTemplate(dataSource);
        this.masterM1 = KeyMaterialLoader.generateKey();

        JdbcKeyManageService keyManageService = new JdbcKeyManageService(
                this.jdbcTemplate,
                new JweKeyProtector("m1", this.masterM1));

        SettingDataEncryptionManageService encryptionManageService = new SettingDataEncryptionManageService(
                new DefaultSettingService(new InMemorySettingStore()),
                keyManageService);

        this.mockMvc = MockMvcBuilders.standaloneSetup(
                new CryptoKeyManagementController(keyManageService),
                new DataEncryptionManagementController(encryptionManageService)
        ).build();
    }

    @Test
    void decoupledKeyCrudEncryptionPolicyGuardAndRewrapEndpointsWorkEndToEnd() throws Exception {
        // 1. Default policy starts disabled (plaintext mode) and exposes supported algorithms
        MvcResult initialPolicyRes = this.mockMvc.perform(get("/admin/api/crypto/encryption"))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode initialPolicy = JSON.readTree(initialPolicyRes.getResponse().getContentAsString());
        assertThat(initialPolicy.get("enabled").asBoolean()).isFalse();
        assertThat(initialPolicy.get("alg").isNull()).isTrue();
        assertThat(initialPolicy.get("kid").isNull()).isTrue();

        MvcResult algsRes = this.mockMvc.perform(get("/admin/api/crypto/encryption/algorithms"))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode algsJson = JSON.readTree(algsRes.getResponse().getContentAsString());
        assertThat(algsJson.toString()).contains("A256GCM", "A128GCM", "A256CBC-HS512");

        // 2. Generating a DISABLED key via POST is rejected -> 400 Bad Request
        this.mockMvc.perform(post("/admin/api/crypto/keys")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"alg\":\"A256GCM\",\"kid\":\"bad-disabled\",\"status\":\"DISABLED\"}"))
                .andExpect(status().isBadRequest());

        // 3. Create k1 as ACTIVE; verify DTO response has no primary, material, or audit timestamps
        MvcResult createK1Res = this.mockMvc.perform(post("/admin/api/crypto/keys")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"alg\":\"A256GCM\",\"kid\":\"k1\"}"))
                .andExpect(status().isCreated())
                .andReturn();
        JsonNode k1Json = JSON.readTree(createK1Res.getResponse().getContentAsString());
        assertThat(k1Json.get("alg").asString()).isEqualTo("A256GCM");
        assertThat(k1Json.get("kid").asString()).isEqualTo("k1");
        assertThat(k1Json.get("status").asString()).isEqualTo("ACTIVE");
        assertThat(k1Json.has("primary")).isFalse();
        assertThat(k1Json.has("material")).isFalse();
        assertThat(k1Json.has("createdDate")).isFalse();

        // Duplicate kid -> 409 Conflict
        this.mockMvc.perform(post("/admin/api/crypto/keys")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"alg\":\"A256GCM\",\"kid\":\"k1\"}"))
                .andExpect(status().isConflict());

        // 4. Enable data encryption bound to k1 via PUT /admin/api/crypto/encryption
        MvcResult enablePolicyRes = this.mockMvc.perform(put("/admin/api/crypto/encryption")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":true,\"alg\":\"A256GCM\",\"kid\":\"k1\"}"))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode enabledPolicy = JSON.readTree(enablePolicyRes.getResponse().getContentAsString());
        assertThat(enabledPolicy.get("enabled").asBoolean()).isTrue();
        assertThat(enabledPolicy.get("alg").asString()).isEqualTo("A256GCM");
        assertThat(enabledPolicy.get("kid").asString()).isEqualTo("k1");

        // 5. Create k2, switch data encryption to k2 via PATCH /admin/api/crypto/encryption
        this.mockMvc.perform(post("/admin/api/crypto/keys")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"kid\":\"k2\"}"))
                .andExpect(status().isCreated());

        MvcResult rotatePolicyRes = this.mockMvc.perform(patch("/admin/api/crypto/encryption")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"kid\":\"k2\"}"))
                .andExpect(status().isOk())
                .andReturn();
        assertThat(JSON.readTree(rotatePolicyRes.getResponse().getContentAsString()).get("kid").asString())
                .isEqualTo("k2");

        // 7. Now k1 is no longer bound to active encryption -> PUT disable & DELETE k1 succeed
        this.mockMvc.perform(put("/admin/api/crypto/keys/k1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isBadRequest());

        MvcResult disableK1Res = this.mockMvc.perform(put("/admin/api/crypto/keys/k1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"DISABLED\"}"))
                .andExpect(status().isOk())
                .andReturn();
        assertThat(JSON.readTree(disableK1Res.getResponse().getContentAsString()).get("status").asString())
                .isEqualTo("DISABLED");

        // Binding encryption back to DISABLED key k1 -> 409 Conflict; unknown key -> 400 Bad Request
        this.mockMvc.perform(put("/admin/api/crypto/encryption")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":true,\"alg\":\"A256GCM\",\"kid\":\"k1\"}"))
                .andExpect(status().isConflict());
        this.mockMvc.perform(put("/admin/api/crypto/encryption")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":true,\"alg\":\"A256GCM\",\"kid\":\"non-existent\"}"))
                .andExpect(status().isBadRequest());

        this.mockMvc.perform(delete("/admin/api/crypto/keys/k1"))
                .andExpect(status().isNoContent());
        this.mockMvc.perform(get("/admin/api/crypto/keys/k1"))
                .andExpect(status().isNotFound());

        // 8. Explicit POST /keys/rewrap after rotating KEK from m1 to m2
        byte[] masterM2 = KeyMaterialLoader.generateKey();
        JdbcKeyManageService rotatedService = new JdbcKeyManageService(
                this.jdbcTemplate,
                new JweKeyProtector(
                        InMemoryKeyRepository.builder()
                                .addKey(JweKeyProtector.MASTER_KEY_ALGORITHM, "m1", this.masterM1)
                                .addKey(JweKeyProtector.MASTER_KEY_ALGORITHM, "m2", masterM2)
                                .build(),
                        "m2"));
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

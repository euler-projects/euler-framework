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
package org.eulerframework.security.kms.web.servlet;

import org.eulerframework.security.kms.JdbcJwkManageService;
import org.eulerframework.security.kms.JweJwkProtector;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.security.crypto.keygen.KeyGenerators;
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

class KmsKeyManagementEndpointTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private KmsKeyManagementEndpoint endpoint;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
                "jdbc:h2:mem:kms_web_test_" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1",
                "sa",
                "");
        new ResourceDatabasePopulator(
                new ClassPathResource("org/eulerframework/security/kms/crypto-jwk-schema.sql"))
                .execute(dataSource);

        JdbcJwkManageService jwkManageService = new JdbcJwkManageService(
                new JdbcTemplate(dataSource),
                new JweJwkProtector("m1", KeyGenerators.secureRandom(32).generateKey()));

        this.endpoint = new KmsKeyManagementEndpoint(jwkManageService);
        this.mockMvc = MockMvcBuilders.routerFunctions(this.endpoint.routerFunction("/kms/keys")).build();
    }

    @Test
    void keyCrudEndpointsManageLifecycleWithoutLeakingKeyMaterial() throws Exception {
        // 1. Generating a RETIRED key via POST is rejected -> 400 Bad Request
        this.mockMvc.perform(post("/kms/keys")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"alg\":\"A256GCM\",\"kid\":\"bad-retired\",\"status\":\"RETIRED\"}"))
                .andExpect(status().isBadRequest());

        // 2. Empty-body POST generates a random A256GCM ACTIVE key
        MvcResult emptyPostRes = this.mockMvc.perform(post("/kms/keys"))
                .andExpect(status().isCreated())
                .andReturn();
        String randomKid = JSON.readTree(emptyPostRes.getResponse().getContentAsString()).get("kid").asString();
        assertThat(randomKid).isNotBlank();
        this.mockMvc.perform(delete("/kms/keys/" + randomKid))
                .andExpect(status().isNoContent());

        // 3. Create k1 as ACTIVE; verify DTO response has no material or internal columns
        MvcResult createK1Res = this.mockMvc.perform(post("/kms/keys")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"alg\":\"A256GCM\",\"kid\":\"k1\"}"))
                .andExpect(status().isCreated())
                .andReturn();
        JsonNode k1Json = JSON.readTree(createK1Res.getResponse().getContentAsString());
        assertThat(k1Json.get("alg").asString()).isEqualTo("A256GCM");
        assertThat(k1Json.get("kty").asString()).isEqualTo("oct");
        assertThat(k1Json.get("kid").asString()).isEqualTo("k1");
        assertThat(k1Json.get("status").asString()).isEqualTo("ACTIVE");
        assertThat(k1Json.has("material")).isFalse();
        assertThat(k1Json.has("jwk")).isFalse();
        assertThat(k1Json.has("createdDate")).isFalse();

        // Duplicate kid -> 409 Conflict
        this.mockMvc.perform(post("/kms/keys")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"alg\":\"A256GCM\",\"kid\":\"k1\"}"))
                .andExpect(status().isConflict());

        // 4. List & get
        MvcResult listRes = this.mockMvc.perform(get("/kms/keys?alg=A256GCM"))
                .andExpect(status().isOk())
                .andReturn();
        assertThat(JSON.readTree(listRes.getResponse().getContentAsString())).hasSize(1);

        // 5. PATCH & PUT lifecycle transitions
        MvcResult patchRes = this.mockMvc.perform(patch("/kms/keys/k1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"DEPRECATED\"}"))
                .andExpect(status().isOk())
                .andReturn();
        assertThat(JSON.readTree(patchRes.getResponse().getContentAsString()).get("status").asString())
                .isEqualTo("DEPRECATED");

        this.mockMvc.perform(put("/kms/keys/k1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isBadRequest());

        MvcResult retireRes = this.mockMvc.perform(put("/kms/keys/k1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"RETIRED\"}"))
                .andExpect(status().isOk())
                .andReturn();
        assertThat(JSON.readTree(retireRes.getResponse().getContentAsString()).get("status").asString())
                .isEqualTo("RETIRED");

        // 6. DELETE & 404
        this.mockMvc.perform(delete("/kms/keys/k1"))
                .andExpect(status().isNoContent());
        this.mockMvc.perform(get("/kms/keys/k1"))
                .andExpect(status().isNotFound());
    }

    @Test
    void supportsProgrammaticCustomBasePath() throws Exception {
        MockMvc customMvc = MockMvcBuilders.routerFunctions(
                this.endpoint.routerFunction("/internal/vault/keys")).build();

        customMvc.perform(get("/internal/vault/keys"))
                .andExpect(status().isOk());
        customMvc.perform(get("/kms/keys"))
                .andExpect(status().isNotFound());
    }
}

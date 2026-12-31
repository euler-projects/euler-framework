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
package org.eulerframework.security.jwk.web.servlet;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.KeyUse;
import com.nimbusds.jose.jwk.gen.ECKeyGenerator;
import org.eulerframework.security.jwk.DefaultJwkMetadata;
import org.eulerframework.security.jwk.IllegalKeyStateTransitionException;
import org.eulerframework.security.jwk.JwkEntry;
import org.eulerframework.security.jwk.JwkManageService;
import org.eulerframework.security.jwk.JwkMetadata;
import org.eulerframework.security.jwk.JwkStatus;
import org.eulerframework.security.jwk.KeyAlreadyExistsException;
import org.eulerframework.security.jwk.KeyNotFoundException;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.util.Assert;
import org.springframework.util.StringUtils;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.security.SecureRandom;
import java.time.Instant;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class JwkManagementEndpointTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private InMemoryJwkManageService manageService;
    private JwkManagementEndpoint endpoint;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        this.manageService = new InMemoryJwkManageService(true);
        this.endpoint = new JwkManagementEndpoint(this.manageService);
        this.mockMvc = MockMvcBuilders.routerFunctions(this.endpoint.routerFunction("/kms/keys")).build();
    }

    @Test
    void keyCrudEndpointsManageSymmetricAndAsymmetricLifecycleWithoutLeakingKeyMaterial() throws Exception {
        // 1. Missing alg, RETIRED status, or unknown alg via POST is rejected -> 400 Bad Request
        this.mockMvc.perform(post("/kms/keys"))
                .andExpect(status().isBadRequest());
        this.mockMvc.perform(post("/kms/keys")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isBadRequest());
        this.mockMvc.perform(post("/kms/keys")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"alg\":\"A256GCM\",\"kid\":\"bad-retired\",\"status\":\"RETIRED\"}"))
                .andExpect(status().isBadRequest());
        this.mockMvc.perform(post("/kms/keys")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"alg\":\"UNKNOWN_ALG\"}"))
                .andExpect(status().isBadRequest());

        // 2. POST with alg only generates a random-kid ACTIVE symmetric key
        MvcResult autoKidRes = this.mockMvc.perform(post("/kms/keys")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"alg\":\"A256GCM\"}"))
                .andExpect(status().isCreated())
                .andReturn();
        JsonNode randomJson = JSON.readTree(autoKidRes.getResponse().getContentAsString());
        String randomKid = randomJson.get("kid").asString();
        assertThat(randomKid).isNotBlank();
        assertThat(randomJson.get("alg").asString()).isEqualTo("A256GCM");
        assertThat(randomJson.get("kty").asString()).isEqualTo("oct");
        assertThat(randomJson.get("status").asString()).isEqualTo("ACTIVE");
        assertThat(randomJson.get("fingerprint").asString()).isNotBlank();
        this.mockMvc.perform(delete("/kms/keys/" + randomKid))
                .andExpect(status().isNoContent());

        // 3. Create symmetric k1 as ACTIVE; verify DTO response has no secret material or internal columns
        MvcResult createK1Res = this.mockMvc.perform(post("/kms/keys")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"alg\":\"A256GCM\",\"kid\":\"k1\"}"))
                .andExpect(status().isCreated())
                .andReturn();
        JsonNode k1Json = JSON.readTree(createK1Res.getResponse().getContentAsString());
        assertThat(k1Json.get("alg").asString()).isEqualTo("A256GCM");
        assertThat(k1Json.get("kty").asString()).isEqualTo("oct");
        assertThat(k1Json.get("kid").asString()).isEqualTo("k1");
        assertThat(k1Json.get("use").asString()).isEqualTo("enc");
        assertThat(k1Json.get("status").asString()).isEqualTo("ACTIVE");
        assertThat(k1Json.get("hasPrivate").asBoolean()).isTrue();
        assertThat(k1Json.get("fingerprint").asString()).isNotBlank();
        assertThat(k1Json.has("material")).isFalse();
        assertThat(k1Json.has("jwk")).isFalse();
        assertThat(k1Json.has("k")).isFalse();
        assertThat(k1Json.has("createdDate")).isFalse();

        // Duplicate kid -> 409 Conflict
        this.mockMvc.perform(post("/kms/keys")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"alg\":\"A256GCM\",\"kid\":\"k1\"}"))
                .andExpect(status().isConflict());

        // 4. Create asymmetric EC signing key in PENDING status
        MvcResult createEcRes = this.mockMvc.perform(post("/kms/keys")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"alg\":\"ES256\",\"kid\":\"ec-1\",\"status\":\"PENDING\"}"))
                .andExpect(status().isCreated())
                .andReturn();
        JsonNode ecJson = JSON.readTree(createEcRes.getResponse().getContentAsString());
        assertThat(ecJson.get("kty").asString()).isEqualTo("EC");
        assertThat(ecJson.get("alg").asString()).isEqualTo("ES256");
        assertThat(ecJson.get("use").asString()).isEqualTo("sig");
        assertThat(ecJson.get("status").asString()).isEqualTo("PENDING");
        assertThat(ecJson.get("hasPrivate").asBoolean()).isTrue();
        assertThat(ecJson.has("d")).isFalse();

        // 5. List & filter by alg & get
        MvcResult listAllRes = this.mockMvc.perform(get("/kms/keys"))
                .andExpect(status().isOk())
                .andReturn();
        assertThat(JSON.readTree(listAllRes.getResponse().getContentAsString())).hasSize(2);

        MvcResult listAesRes = this.mockMvc.perform(get("/kms/keys?alg=A256GCM"))
                .andExpect(status().isOk())
                .andReturn();
        assertThat(JSON.readTree(listAesRes.getResponse().getContentAsString())).hasSize(1);

        MvcResult getK1Res = this.mockMvc.perform(get("/kms/keys/k1"))
                .andExpect(status().isOk())
                .andReturn();
        assertThat(JSON.readTree(getK1Res.getResponse().getContentAsString()).get("kid").asString())
                .isEqualTo("k1");

        // 6. PATCH & PUT lifecycle transitions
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

        // 7. DELETE & 404
        this.mockMvc.perform(delete("/kms/keys/k1"))
                .andExpect(status().isNoContent());
        this.mockMvc.perform(get("/kms/keys/k1"))
                .andExpect(status().isNotFound());
    }

    @Test
    void returnsMethodNotAllowedWhenBackingServiceDoesNotSupportOnlineGeneration() throws Exception {
        JwkManageService generationUnsupportedService = new InMemoryJwkManageService(false);
        MockMvc readOnlyGenMvc = MockMvcBuilders.routerFunctions(
                new JwkManagementEndpoint(generationUnsupportedService).routerFunction("/kms/keys")).build();

        readOnlyGenMvc.perform(post("/kms/keys")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"alg\":\"A256GCM\"}"))
                .andExpect(status().isMethodNotAllowed());
    }

    @Test
    void supportsMultipleIndependentInstancesAtDistinctBasePaths() throws Exception {
        InMemoryJwkManageService cryptoStore = new InMemoryJwkManageService(true);
        InMemoryJwkManageService oauth2Store = new InMemoryJwkManageService(true);

        JwkManagementEndpoint cryptoEndpoint = new JwkManagementEndpoint(cryptoStore);
        JwkManagementEndpoint oauth2Endpoint = new JwkManagementEndpoint(oauth2Store);

        MockMvc multiMvc = MockMvcBuilders.routerFunctions(
                cryptoEndpoint.routerFunction("/internal/crypto/keys")
                        .and(oauth2Endpoint.routerFunction("/internal/oauth2/keys"))
        ).build();

        multiMvc.perform(post("/internal/crypto/keys")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"alg\":\"A256GCM\",\"kid\":\"dek-1\"}"))
                .andExpect(status().isCreated());
        multiMvc.perform(post("/internal/oauth2/keys")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"alg\":\"ES256\",\"kid\":\"sig-1\",\"status\":\"PENDING\"}"))
                .andExpect(status().isCreated());

        // Stores remain strictly isolated
        multiMvc.perform(get("/internal/crypto/keys/dek-1")).andExpect(status().isOk());
        multiMvc.perform(get("/internal/crypto/keys/sig-1")).andExpect(status().isNotFound());
        multiMvc.perform(get("/internal/oauth2/keys/sig-1")).andExpect(status().isOk());
        multiMvc.perform(get("/internal/oauth2/keys/dek-1")).andExpect(status().isNotFound());
        multiMvc.perform(get("/kms/keys")).andExpect(status().isNotFound());
    }

    private static final class InMemoryJwkManageService implements JwkManageService {

        private static final SecureRandom RANDOM = new SecureRandom();

        private final boolean generationEnabled;
        private final Map<String, JwkEntry> entries = new LinkedHashMap<>();

        private InMemoryJwkManageService(boolean generationEnabled) {
            this.generationEnabled = generationEnabled;
        }

        @Override
        public JwkMetadata generateJwk(JwkMetadata spec) {
            if (!this.generationEnabled) {
                return JwkManageService.super.generateJwk(spec);
            }
            Assert.notNull(spec, "spec must not be null");
            Assert.hasText(spec.getAlg(), "alg must not be blank");
            JwkStatus status = spec.getStatus() != null ? spec.getStatus() : JwkStatus.ACTIVE;
            if (status != JwkStatus.ACTIVE && status != JwkStatus.PENDING) {
                throw new IllegalArgumentException("Newly generated keys must have ACTIVE or PENDING status");
            }
            String alg = Objects.requireNonNull(spec.getAlg()).trim().toUpperCase(Locale.ROOT);
            String kid = StringUtils.hasText(spec.getKid())
                    ? Objects.requireNonNull(spec.getKid())
                    : UUID.randomUUID().toString();
            JwkEntry generated = switch (alg) {
                case "A256GCM" -> {
                    byte[] bytes = new byte[32];
                    RANDOM.nextBytes(bytes);
                    yield new JwkEntry(alg, kid, bytes, status);
                }
                case "ES256" -> {
                    try {
                        JWK ec = new ECKeyGenerator(Curve.P_256)
                                .keyID(kid)
                                .algorithm(JWSAlgorithm.ES256)
                                .keyUse(KeyUse.SIGNATURE)
                                .issueTime(Date.from(Instant.now()))
                                .generate();
                        yield new JwkEntry(ec, status);
                    }
                    catch (JOSEException ex) {
                        throw new IllegalStateException(ex);
                    }
                }
                default -> throw new IllegalArgumentException("Unsupported alg: " + alg);
            };
            return saveJwk(generated);
        }

        @Override
        public JwkMetadata saveJwk(JwkEntry entry) {
            Objects.requireNonNull(entry, "entry must not be null");
            if (this.entries.containsKey(entry.kid())) {
                throw new KeyAlreadyExistsException(entry.kid(), this.entries.get(entry.kid()).alg());
            }
            this.entries.put(entry.kid(), entry);
            return DefaultJwkMetadata.from(entry);
        }

        @Override
        public @Nullable JwkMetadata loadJwkByKid(String kid) {
            JwkEntry entry = this.entries.get(kid);
            return entry != null ? DefaultJwkMetadata.from(entry) : null;
        }

        @Override
        public List<JwkMetadata> listJwks(@Nullable String alg) {
            return this.entries.values().stream()
                    .filter(e -> !StringUtils.hasText(alg) || e.alg().equalsIgnoreCase(alg))
                    .<JwkMetadata>map(DefaultJwkMetadata::from)
                    .toList();
        }

        @Override
        public @Nullable JWK loadPublicJwkByKid(String kid) {
            JwkEntry entry = this.entries.get(kid);
            if (entry == null || entry.status() == JwkStatus.RETIRED) {
                return null;
            }
            return entry.jwk().toPublicJWK();
        }

        @Override
        public List<JWK> listPublicJwks() {
            return this.entries.values().stream()
                    .filter(e -> e.status() != JwkStatus.RETIRED)
                    .map(e -> e.jwk().toPublicJWK())
                    .filter(Objects::nonNull)
                    .toList();
        }

        @Override
        public @Nullable JwkEntry loadJwkEntryByKid(String kid) {
            return this.entries.get(kid);
        }

        @Override
        public List<JwkEntry> listJwkEntriesByStatus(JwkStatus status) {
            return this.entries.values().stream()
                    .filter(e -> e.status() == status)
                    .toList();
        }

        @Override
        public List<JwkEntry> listJwkEntries() {
            return List.copyOf(this.entries.values());
        }

        @Override
        public void updateJwk(JwkMetadata jwk) {
            Objects.requireNonNull(jwk, "jwk must not be null");
            String kid = Objects.requireNonNull(jwk.getKid(), "kid must not be null");
            Assert.notNull(jwk.getStatus(), "status must not be null");
            mutateStatus(kid, jwk.getAlg(), jwk.getStatus());
        }

        @Override
        public void updateJwk(JwkEntry entry) {
            Objects.requireNonNull(entry, "entry must not be null");
            if (!this.entries.containsKey(entry.kid())) {
                throw new KeyNotFoundException(entry.kid());
            }
            this.entries.put(entry.kid(), entry);
        }

        @Override
        public void patchJwk(JwkMetadata jwk) {
            Objects.requireNonNull(jwk, "jwk must not be null");
            String kid = Objects.requireNonNull(jwk.getKid(), "kid must not be null");
            mutateStatus(kid, jwk.getAlg(), jwk.getStatus());
        }

        @Override
        public void deleteJwk(String kid) {
            if (this.entries.remove(kid) == null) {
                throw new KeyNotFoundException(kid);
            }
        }

        @Override
        public String getFingerprint() {
            return JwkEntry.hashFingerprints(this.entries.values());
        }

        private void mutateStatus(String kid, @Nullable String requestedAlg, @Nullable JwkStatus requestedStatus) {
            JwkEntry existing = this.entries.get(kid);
            if (existing == null) {
                throw new KeyNotFoundException(kid);
            }
            if (StringUtils.hasText(requestedAlg) && !existing.alg().equalsIgnoreCase(requestedAlg)) {
                throw new IllegalArgumentException("Key algorithm is immutable");
            }
            JwkStatus nextStatus = requestedStatus != null ? requestedStatus : existing.status();
            if (existing.status() == JwkStatus.RETIRED && nextStatus == JwkStatus.PENDING) {
                throw new IllegalKeyStateTransitionException("Cannot transition RETIRED to PENDING");
            }
            this.entries.put(kid, new JwkEntry(existing.jwk(), nextStatus));
        }
    }
}

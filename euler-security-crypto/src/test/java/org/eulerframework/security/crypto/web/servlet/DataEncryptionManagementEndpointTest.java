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
package org.eulerframework.security.crypto.web.servlet;

import com.google.common.base.Ticker;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.KeyUse;
import com.nimbusds.jose.jwk.gen.ECKeyGenerator;
import org.eulerframework.security.crypto.policy.DataEncryptionPolicy;
import org.eulerframework.security.crypto.policy.DataEncryptionPolicySource;
import org.eulerframework.security.crypto.policy.InMemoryDataEncryptionPolicySource;
import org.eulerframework.security.crypto.policy.SettingStoreDataEncryptionPolicySource;
import org.eulerframework.security.jwk.DefaultJwkMetadata;
import org.eulerframework.security.jwk.InMemoryJwkRepository;
import org.eulerframework.security.jwk.JwkEntry;
import org.eulerframework.security.jwk.JwkManageService;
import org.eulerframework.security.jwk.JwkMetadata;
import org.eulerframework.security.jwk.JwkRepository;
import org.eulerframework.security.jwk.JwkStatus;
import org.eulerframework.security.jwk.KeyAlreadyExistsException;
import org.eulerframework.security.jwk.KeyNotFoundException;
import org.eulerframework.security.jwk.ManagedJwkRepository;
import org.eulerframework.setting.InMemorySettingStore;
import org.eulerframework.setting.SettingStore;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.keygen.KeyGenerators;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.util.Assert;
import org.springframework.util.StringUtils;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class DataEncryptionManagementEndpointTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private InMemoryJwkManageServiceStub jwkManageService;
    private SettingStore settingStore;
    private DataEncryptionManagementEndpoint endpoint;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        this.jwkManageService = new InMemoryJwkManageServiceStub();
        this.settingStore = new InMemorySettingStore();
        DataEncryptionPolicySource policySource = new SettingStoreDataEncryptionPolicySource(this.settingStore);
        JwkRepository jwkRepository = new ManagedJwkRepository(this.jwkManageService);

        this.endpoint = new DataEncryptionManagementEndpoint(policySource, jwkRepository);
        this.mockMvc = MockMvcBuilders.routerFunctions(this.endpoint.routerFunction("/crypto")).build();
    }

    @Test
    void dataEncryptionPolicyEndpointsEnforceKeyValidationAndSupportPutAndPatch() throws Exception {
        // 1. Default policy starts disabled (plaintext mode) and exposes supported algorithms
        MvcResult initialPolicyRes = this.mockMvc.perform(get("/crypto/encryption-policy"))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode initialPolicy = JSON.readTree(initialPolicyRes.getResponse().getContentAsString());
        assertThat(initialPolicy.get("enabled").asBoolean()).isFalse();
        assertThat(initialPolicy.get("alg").isNull()).isTrue();
        assertThat(initialPolicy.get("kid").isNull()).isTrue();

        MvcResult algsRes = this.mockMvc.perform(get("/crypto/encryption-algorithms"))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode algsJson = JSON.readTree(algsRes.getResponse().getContentAsString());
        assertThat(algsJson.toString()).contains("A256GCM", "A128GCM", "A256CBC-HS512");

        // 2. Seed ACTIVE, PENDING, DEPRECATED, RETIRED, and asymmetric keys via JwkManageService SPI
        this.jwkManageService.createJwk(new JwkEntry("A256GCM", "k1", KeyGenerators.secureRandom(32).generateKey(), JwkStatus.ACTIVE));
        this.jwkManageService.createJwk(new JwkEntry("A256GCM", "k2", KeyGenerators.secureRandom(32).generateKey(), JwkStatus.ACTIVE));
        this.jwkManageService.createJwk(new JwkEntry("A128GCM", "k128", KeyGenerators.secureRandom(16).generateKey(), JwkStatus.ACTIVE));
        this.jwkManageService.createJwk(new JwkEntry("A256GCM", "k-pending", KeyGenerators.secureRandom(32).generateKey(), JwkStatus.PENDING));
        this.jwkManageService.createJwk(new JwkEntry("A256GCM", "k-deprecated", KeyGenerators.secureRandom(32).generateKey(), JwkStatus.DEPRECATED));
        this.jwkManageService.createJwk(new JwkEntry("A256GCM", "k-retired", KeyGenerators.secureRandom(32).generateKey(), JwkStatus.RETIRED));
        ECKey ecKey = new ECKeyGenerator(Curve.P_256)
                .keyID("ec-sig-1")
                .algorithm(JWSAlgorithm.ES256)
                .keyUse(KeyUse.SIGNATURE)
                .issueTime(new Date(1_700_000_000_000L))
                .generate();
        this.jwkManageService.createJwk(new JwkEntry(ecKey, JwkStatus.ACTIVE));

        // 2b. GET /crypto/encryption-keys returns ONLY eligible ACTIVE symmetric keys without key material
        MvcResult allAvailableRes = this.mockMvc.perform(get("/crypto/encryption-keys"))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode allAvailable = JSON.readTree(allAvailableRes.getResponse().getContentAsString());
        assertThat(allAvailable).hasSize(3);
        assertThat(allAvailable.toString()).contains("\"k1\"", "\"k2\"", "\"k128\"")
                .doesNotContain("k-pending", "k-deprecated", "k-retired", "ec-sig-1", "\"k\":");

        MvcResult a128Res = this.mockMvc.perform(get("/crypto/encryption-keys").param("alg", "a128gcm"))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode a128Keys = JSON.readTree(a128Res.getResponse().getContentAsString());
        assertThat(a128Keys).hasSize(1);
        assertThat(a128Keys.get(0).get("kid").asString()).isEqualTo("k128");
        assertThat(a128Keys.get(0).get("alg").asString()).isEqualTo("A128GCM");
        assertThat(a128Keys.get(0).get("status").asString()).isEqualTo("ACTIVE");
        assertThat(a128Keys.get(0).get("fingerprint").asString()).isNotBlank();

        // Single-key lookup returns full metadata including SHA-256 fingerprint, or 404 when absent
        MvcResult singleKeyRes = this.mockMvc.perform(get("/crypto/encryption-keys/k1"))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode singleKey = JSON.readTree(singleKeyRes.getResponse().getContentAsString());
        assertThat(singleKey.get("kid").asString()).isEqualTo("k1");
        assertThat(singleKey.get("alg").asString()).isEqualTo("A256GCM");
        assertThat(singleKey.get("status").asString()).isEqualTo("ACTIVE");
        assertThat(singleKey.get("fingerprint").asString()).isNotBlank();

        this.mockMvc.perform(get("/crypto/encryption-keys/non-existent"))
                .andExpect(status().isNotFound());

        MvcResult unsupportedAlgRes = this.mockMvc.perform(get("/crypto/encryption-keys").param("alg", "ES256"))
                .andExpect(status().isOk())
                .andReturn();
        assertThat(JSON.readTree(unsupportedAlgRes.getResponse().getContentAsString())).isEmpty();

        this.mockMvc.perform(get("/crypto/encryption-keys").param("alg", "bad alg"))
                .andExpect(status().isBadRequest());

        // 3. Enable data encryption bound to k1 via PUT /crypto/encryption-policy
        MvcResult enablePolicyRes = this.mockMvc.perform(put("/crypto/encryption-policy")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":true,\"alg\":\"A256GCM\",\"kid\":\"k1\"}"))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode enabledPolicy = JSON.readTree(enablePolicyRes.getResponse().getContentAsString());
        assertThat(enabledPolicy.get("enabled").asBoolean()).isTrue();
        assertThat(enabledPolicy.get("alg").asString()).isEqualTo("A256GCM");
        assertThat(enabledPolicy.get("kid").asString()).isEqualTo("k1");

        // 4. Switch data encryption to k2 via PATCH /crypto/encryption-policy
        MvcResult rotatePolicyRes = this.mockMvc.perform(patch("/crypto/encryption-policy")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"kid\":\"k2\"}"))
                .andExpect(status().isOk())
                .andReturn();
        assertThat(JSON.readTree(rotatePolicyRes.getResponse().getContentAsString()).get("kid").asString())
                .isEqualTo("k2");

        // 5. Binding encryption to RETIRED key -> 409 Conflict; unknown key -> 400 Bad Request
        this.mockMvc.perform(put("/crypto/encryption-policy")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":true,\"alg\":\"A256GCM\",\"kid\":\"k-retired\"}"))
                .andExpect(status().isConflict());
        this.mockMvc.perform(put("/crypto/encryption-policy")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":true,\"alg\":\"A256GCM\",\"kid\":\"non-existent\"}"))
                .andExpect(status().isBadRequest());

        // 6. Disabling preserves previously configured alg/kid in SettingStore so re-enabling restores the same key
        MvcResult disableRes = this.mockMvc.perform(put("/crypto/encryption-policy")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":false}"))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode disabledPolicy = JSON.readTree(disableRes.getResponse().getContentAsString());
        assertThat(disabledPolicy.get("enabled").asBoolean()).isFalse();
        assertThat(disabledPolicy.get("alg").asString()).isEqualTo("A256GCM");
        assertThat(disabledPolicy.get("kid").asString()).isEqualTo("k2");

        // Verify persisted setting survives a fresh GET and re-enables cleanly via PATCH {"enabled":true}
        MvcResult reloadedDisabledRes = this.mockMvc.perform(get("/crypto/encryption-policy"))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode reloadedDisabled = JSON.readTree(reloadedDisabledRes.getResponse().getContentAsString());
        assertThat(reloadedDisabled.get("enabled").asBoolean()).isFalse();
        assertThat(reloadedDisabled.get("alg").asString()).isEqualTo("A256GCM");
        assertThat(reloadedDisabled.get("kid").asString()).isEqualTo("k2");

        MvcResult reenableRes = this.mockMvc.perform(patch("/crypto/encryption-policy")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":true}"))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode reenabledPolicy = JSON.readTree(reenableRes.getResponse().getContentAsString());
        assertThat(reenabledPolicy.get("enabled").asBoolean()).isTrue();
        assertThat(reenabledPolicy.get("alg").asString()).isEqualTo("A256GCM");
        assertThat(reenabledPolicy.get("kid").asString()).isEqualTo("k2");

        // 7. Disabling still succeeds even if the retained key was later retired
        this.jwkManageService.patchJwk(new DefaultJwkMetadata("k2", null, null, null, null, null, JwkStatus.RETIRED));
        MvcResult disableWithRetiredKeyRes = this.mockMvc.perform(patch("/crypto/encryption-policy")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":false}"))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode disabledWithRetiredKey = JSON.readTree(disableWithRetiredKeyRes.getResponse().getContentAsString());
        assertThat(disabledWithRetiredKey.get("enabled").asBoolean()).isFalse();
        assertThat(disabledWithRetiredKey.get("alg").asString()).isEqualTo("A256GCM");
        assertThat(disabledWithRetiredKey.get("kid").asString()).isEqualTo("k2");

        // Re-enabling while the retained key is retired fails with 409 Conflict
        this.mockMvc.perform(patch("/crypto/encryption-policy")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":true}"))
                .andExpect(status().isConflict());
    }

    @Test
    void settingStorePolicySourceSupportsTtlCachingDirectLoadAndInsertIfAbsent() {
        SettingStore sharedStore = new InMemorySettingStore();
        AtomicLong nanosNodeA = new AtomicLong();
        AtomicLong nanosNodeB = new AtomicLong();
        Ticker tickerA = new Ticker() {
            @Override
            public long read() {
                return nanosNodeA.get();
            }
        };
        Ticker tickerB = new Ticker() {
            @Override
            public long read() {
                return nanosNodeB.get();
            }
        };

        SettingStoreDataEncryptionPolicySource nodeA = new SettingStoreDataEncryptionPolicySource(
                sharedStore,
                SettingStoreDataEncryptionPolicySource.DEFAULT_NAMESPACE,
                SettingStoreDataEncryptionPolicySource.DEFAULT_SETTING_KEY,
                Duration.ofSeconds(5),
                tickerA);
        SettingStoreDataEncryptionPolicySource nodeB = new SettingStoreDataEncryptionPolicySource(
                sharedStore,
                SettingStoreDataEncryptionPolicySource.DEFAULT_NAMESPACE,
                SettingStoreDataEncryptionPolicySource.DEFAULT_SETTING_KEY,
                Duration.ofSeconds(5),
                tickerB);

        assertThat(nodeA.getPolicy()).isEqualTo(DataEncryptionPolicy.DISABLED);
        assertThat(nodeB.getPolicy()).isEqualTo(DataEncryptionPolicy.DISABLED);

        DataEncryptionPolicy initial = DataEncryptionPolicy.enabled("A256GCM", "k1");
        assertThat(nodeA.initializeIfAbsent(initial)).isTrue();
        assertThat(nodeA.initializeIfAbsent(DataEncryptionPolicy.enabled("A128GCM", "ignored"))).isFalse();

        // Node A invalidated immediately; Node B sees live truth via loadPolicy() and converges via TTL on getPolicy()
        assertThat(nodeA.getPolicy()).isEqualTo(initial);
        assertThat(nodeB.loadPolicy()).isEqualTo(initial);
        assertThat(nodeB.getPolicy()).isEqualTo(DataEncryptionPolicy.DISABLED);
        nanosNodeB.addAndGet(Duration.ofSeconds(6).toNanos());
        assertThat(nodeB.getPolicy()).isEqualTo(initial);
    }

    @Test
    void supportsProgrammaticCustomBasePath() throws Exception {
        MockMvc customMvc = MockMvcBuilders.routerFunctions(
                this.endpoint.routerFunction("/internal/crypto")).build();

        customMvc.perform(get("/internal/crypto/encryption-policy"))
                .andExpect(status().isOk());
        customMvc.perform(get("/internal/crypto/encryption-algorithms"))
                .andExpect(status().isOk());
        customMvc.perform(get("/internal/crypto/encryption-keys"))
                .andExpect(status().isOk());
        customMvc.perform(get("/crypto/encryption-policy"))
                .andExpect(status().isNotFound());
    }

    @Test
    void supportsPureInMemoryPolicySourceAndJwkRepositoryWithoutSettingStore() throws Exception {
        JwkRepository inMemoryRepo = InMemoryJwkRepository.builder()
                .addKey("A256GCM", "mem-active", KeyGenerators.secureRandom(32).generateKey(), JwkStatus.ACTIVE)
                .addKey("A256GCM", "mem-deprecated", KeyGenerators.secureRandom(32).generateKey(), JwkStatus.DEPRECATED)
                .build();
        InMemoryDataEncryptionPolicySource inMemoryPolicy = new InMemoryDataEncryptionPolicySource();
        DataEncryptionManagementEndpoint inMemoryEndpoint =
                new DataEncryptionManagementEndpoint(inMemoryPolicy, inMemoryRepo);
        MockMvc mvc = MockMvcBuilders.routerFunctions(inMemoryEndpoint.routerFunction("/crypto")).build();

        MvcResult keysRes = mvc.perform(get("/crypto/encryption-keys"))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode keysJson = JSON.readTree(keysRes.getResponse().getContentAsString());
        assertThat(keysJson).hasSize(1);
        assertThat(keysJson.get(0).get("kid").asString()).isEqualTo("mem-active");

        MvcResult putRes = mvc.perform(put("/crypto/encryption-policy")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":true,\"kid\":\"mem-active\"}"))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode policyJson = JSON.readTree(putRes.getResponse().getContentAsString());
        assertThat(policyJson.get("enabled").asBoolean()).isTrue();
        assertThat(policyJson.get("alg").asString()).isEqualTo("A256GCM");
        assertThat(policyJson.get("kid").asString()).isEqualTo("mem-active");
        assertThat(inMemoryPolicy.getPolicy()).isEqualTo(DataEncryptionPolicy.enabled("A256GCM", "mem-active"));

        // Read-only lambda policy source returns 405 Method Not Allowed on writes
        MockMvc readOnlyMvc = MockMvcBuilders.routerFunctions(
                new DataEncryptionManagementEndpoint(() -> DataEncryptionPolicy.DISABLED, inMemoryRepo)
                        .routerFunction("/crypto")).build();
        readOnlyMvc.perform(put("/crypto/encryption-policy")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":true,\"kid\":\"mem-active\"}"))
                .andExpect(status().isMethodNotAllowed());
    }

    private static final class InMemoryJwkManageServiceStub implements JwkManageService {

        private final Map<String, JwkEntry> entries = new LinkedHashMap<>();

        @Override
        public JwkMetadata createJwk(JwkEntry entry) {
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
            return entry != null && entry.status() != JwkStatus.RETIRED ? entry.jwk().toPublicJWK() : null;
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
            Assert.notNull(jwk.getStatus(), "status must not be null");
            patchJwk(jwk);
        }

        @Override
        public void updateJwk(JwkEntry entry) {
            if (!this.entries.containsKey(entry.kid())) {
                throw new KeyNotFoundException(entry.kid());
            }
            this.entries.put(entry.kid(), entry);
        }

        @Override
        public void patchJwk(JwkMetadata jwk) {
            String kid = Objects.requireNonNull(jwk.getKid());
            JwkEntry current = this.entries.get(kid);
            if (current == null) {
                throw new KeyNotFoundException(kid);
            }
            JwkStatus nextStatus = jwk.getStatus() != null ? jwk.getStatus() : current.status();
            this.entries.put(kid, new JwkEntry(current.jwk(), nextStatus));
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

        @Override
        public int rewrapJwks() {
            return 0;
        }
    }
}

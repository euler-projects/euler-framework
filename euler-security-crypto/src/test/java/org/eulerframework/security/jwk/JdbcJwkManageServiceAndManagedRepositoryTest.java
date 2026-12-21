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
package org.eulerframework.security.jwk;

import com.nimbusds.jose.JWEObject;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.JWKMatcher;
import com.nimbusds.jose.jwk.JWKSelector;
import com.nimbusds.jose.jwk.KeyUse;
import com.nimbusds.jose.jwk.gen.ECKeyGenerator;
import org.eulerframework.security.crypto.InMemoryKeyRepository;
import org.eulerframework.security.crypto.JweKeyProtector;
import org.eulerframework.security.crypto.KeyAlreadyExistsException;
import org.eulerframework.security.crypto.KeyMaterialLoader;
import org.eulerframework.security.crypto.KeyNotFoundException;
import org.eulerframework.security.crypto.KeyProtector;
import org.eulerframework.security.crypto.KeyRepository;
import org.eulerframework.security.jwk.source.ManagedJwkSource;
import org.eulerframework.security.util.JwkUtils;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabase;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseBuilder;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseType;

import java.util.Date;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class JdbcJwkManageServiceAndManagedRepositoryTest {

    private EmbeddedDatabase db;
    private JdbcTemplate jdbcTemplate;
    private KeyProtector keyProtector;
    private JdbcJwkManageService manageService;

    @BeforeEach
    void setUp() {
        this.db = new EmbeddedDatabaseBuilder()
                .setType(EmbeddedDatabaseType.H2)
                .generateUniqueName(true)
                .addScript("org/eulerframework/security/jwk/crypto-jwk-schema.sql")
                .build();
        this.jdbcTemplate = new JdbcTemplate(this.db);
        this.keyProtector = new JweKeyProtector("master-01", KeyMaterialLoader.generateKey());
        this.manageService = new JdbcJwkManageService(this.jdbcTemplate, this.keyProtector);
    }

    @AfterEach
    void tearDown() {
        this.db.shutdown();
    }

    @Test
    void crudLifecycleFingerprintAndManagedJwkSourceIntegration() throws Exception {
        assertThat(this.manageService.getFingerprint()).isEqualTo(JwkUtils.EMPTY_FINGERPRINT);

        ECKey ecJwk = generateEcKey("ec-1", 1_700_000_000_000L);
        ManagedJwk created = this.manageService.createJwk(new JwkEntry(ecJwk, JwkStatus.PENDING));
        assertThat(created.getKid()).isEqualTo("ec-1");
        assertThat(created.getStatus()).isEqualTo(JwkStatus.PENDING);
        assertThat(created.getJwk().toJSONString()).isEqualTo(ecJwk.toJSONString());

        // Duplicate kid rejected
        assertThatThrownBy(() -> this.manageService.createJwk(new JwkEntry(ecJwk, JwkStatus.PENDING)))
                .isInstanceOf(KeyAlreadyExistsException.class);

        // Stored envelope is KEK-wrapped RFC 7517 Encrypted JWK
        String storedData = this.jdbcTemplate.queryForObject(
                "SELECT data FROM crypto_jwk WHERE kid = ?", String.class, "ec-1");
        JWEObject parsed = JWEObject.parse(storedData);
        assertThat(parsed.getHeader().getKeyID()).isEqualTo("master-01");
        assertThat(parsed.getHeader().getContentType()).isEqualTo(JweKeyProtector.CONTENT_TYPE_JWK_JSON);

        String pendingFingerprint = this.manageService.getFingerprint();
        assertThat(pendingFingerprint).isNotEqualTo(JwkUtils.EMPTY_FINGERPRINT);

        ManagedJwkRepository repository = new ManagedJwkRepository(this.manageService);
        ManagedJwkSource source = new ManagedJwkSource(repository);
        JWKSelector anySelector = new JWKSelector(new JWKMatcher.Builder().build());

        // PENDING is published in /jwks but not eligible for signing
        assertThat(source.get(anySelector, null)).hasSize(1);
        assertThat(source.signingJwkSource().get(anySelector, null)).isEmpty();

        // Status-only patch MUST update fingerprint so ManagedJwkSource.reload() picks up ACTIVE
        DefaultManagedJwk patchStatus = new DefaultManagedJwk();
        patchStatus.setKid("ec-1");
        patchStatus.setStatus(JwkStatus.ACTIVE);
        this.manageService.patchJwk(patchStatus);

        String activeFingerprint = this.manageService.getFingerprint();
        assertThat(activeFingerprint).isNotEqualTo(pendingFingerprint);

        source.reload();
        List<JWK> signingKeys = source.signingJwkSource().get(anySelector, null);
        assertThat(signingKeys).hasSize(1);
        assertThat(signingKeys.getFirst().getKeyID()).isEqualTo("ec-1");

        // Full update and JWK-only patch
        ECKey rotatedJwk = generateEcKey("ec-1", 1_700_000_060_000L);
        DefaultManagedJwk patchKeyOnly = new DefaultManagedJwk();
        patchKeyOnly.setKid("ec-1");
        patchKeyOnly.setJwk(rotatedJwk);
        this.manageService.patchJwk(patchKeyOnly);

        ManagedJwk reloaded = this.manageService.getJwk("ec-1");
        assertThat(reloaded).isNotNull();
        assertThat(reloaded.getStatus()).isEqualTo(JwkStatus.ACTIVE);
        assertThat(reloaded.getJwk().toJSONString()).isEqualTo(rotatedJwk.toJSONString());
        assertThat(this.manageService.getFingerprint()).isNotEqualTo(activeFingerprint);

        // Delete and missing-kid errors
        this.manageService.deleteJwk("ec-1");
        assertThat(this.manageService.getJwk("ec-1")).isNull();
        assertThat(this.manageService.listJwks()).isEmpty();
        assertThat(this.manageService.getFingerprint()).isEqualTo(JwkUtils.EMPTY_FINGERPRINT);

        assertThatThrownBy(() -> this.manageService.deleteJwk("ec-1"))
                .isInstanceOf(KeyNotFoundException.class);
        assertThatThrownBy(() -> this.manageService.patchJwk(patchStatus))
                .isInstanceOf(KeyNotFoundException.class);
    }

    @Test
    void supportsCustomTableNameAndExplicitKekRewrap() throws Exception {
        this.jdbcTemplate.execute("""
                CREATE TABLE oauth2_jwk (
                    kid           VARCHAR(128) NOT NULL,
                    iat           TIMESTAMP    NOT NULL,
                    status        VARCHAR(16)  NOT NULL,
                    data          TEXT         NOT NULL,
                    fingerprint   BLOB         NOT NULL,
                    created_date  TIMESTAMP    NOT NULL,
                    modified_date TIMESTAMP    NOT NULL,
                    PRIMARY KEY (kid)
                )
                """);

        byte[] masterV1 = KeyMaterialLoader.generateKey();
        byte[] masterV2 = KeyMaterialLoader.generateKey();

        JdbcJwkManageService v1Service = new JdbcJwkManageService(
                this.jdbcTemplate, new JweKeyProtector("m1", masterV1), "oauth2_jwk");
        ECKey jwk = generateEcKey("oauth2-ec-1", 1_700_000_000_000L);
        v1Service.createJwk(new JwkEntry(jwk, JwkStatus.ACTIVE));
        String fpBefore = v1Service.getFingerprint();

        KeyRepository dualMasters = InMemoryKeyRepository.builder()
                .addKey(JweKeyProtector.MASTER_KEY_ALGORITHM, "m1", masterV1)
                .addKey(JweKeyProtector.MASTER_KEY_ALGORITHM, "m2", masterV2)
                .build();
        JdbcJwkManageService v2Service = new JdbcJwkManageService(
                this.jdbcTemplate, new JweKeyProtector(dualMasters, "m2"), "oauth2_jwk");

        assertThat(v2Service.rewrapJwks()).isEqualTo(1);
        assertThat(v2Service.rewrapJwks()).isEqualTo(0);
        assertThat(v2Service.getFingerprint()).isEqualTo(fpBefore);

        String storedData = this.jdbcTemplate.queryForObject(
                "SELECT data FROM oauth2_jwk WHERE kid = ?", String.class, "oauth2-ec-1");
        assertThat(JWEObject.parse(storedData).getHeader().getKeyID()).isEqualTo("m2");

        // After rewrap, m1 can be dropped
        JdbcJwkManageService v2OnlyService = new JdbcJwkManageService(
                this.jdbcTemplate, new JweKeyProtector("m2", masterV2), "oauth2_jwk");
        ManagedJwk loaded = v2OnlyService.getJwk("oauth2-ec-1");
        assertThat(loaded).isNotNull();
        assertThat(loaded.getJwk().toJSONString()).isEqualTo(jwk.toJSONString());
    }

    private static ECKey generateEcKey(String kid, long issueTimeMillis) throws Exception {
        return new ECKeyGenerator(Curve.P_256)
                .keyID(kid)
                .algorithm(JWSAlgorithm.ES256)
                .keyUse(KeyUse.SIGNATURE)
                .issueTime(new Date(issueTimeMillis))
                .generate();
    }
}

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
package org.eulerframework.security.jwk.vault;

import com.google.common.base.Ticker;
import com.nimbusds.jose.JWEObject;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.JWKMatcher;
import com.nimbusds.jose.jwk.JWKSelector;
import com.nimbusds.jose.jwk.KeyUse;
import com.nimbusds.jose.jwk.gen.ECKeyGenerator;
import org.eulerframework.security.crypto.encrypt.JweTextEncryptor;
import org.eulerframework.security.jwk.DefaultJwkMetadata;
import org.eulerframework.security.jwk.InMemoryJwkRepository;
import org.eulerframework.security.jwk.JwkEntry;
import org.eulerframework.security.jwk.JwkMetadata;
import org.eulerframework.security.jwk.JwkRepository;
import org.eulerframework.security.jwk.JwkStatus;
import org.eulerframework.security.jwk.JwkUtils;
import org.eulerframework.security.jwk.KeyAlreadyExistsException;
import org.eulerframework.security.jwk.KeyNotFoundException;
import org.eulerframework.security.jwk.ManagedJwkRepository;
import org.eulerframework.security.jwk.ManagedJwkRepository.SeedMode;
import org.eulerframework.security.jwk.source.RepositoryJwkSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabase;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseBuilder;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseType;
import org.springframework.security.crypto.keygen.KeyGenerators;

import java.time.Duration;
import java.util.Date;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class JdbcJwkManageServiceAndManagedRepositoryTest {

    private EmbeddedDatabase db;
    private JdbcTemplate jdbcTemplate;
    private CountingJwkProtector jwkProtector;
    private JdbcJwkManageService manageService;

    @BeforeEach
    void setUp() {
        this.db = new EmbeddedDatabaseBuilder()
                .setType(EmbeddedDatabaseType.H2)
                .generateUniqueName(true)
                .addScript("org/eulerframework/security/jwk/vault/crypto-jwk-schema.sql")
                .build();
        this.jdbcTemplate = new JdbcTemplate(this.db);
        this.jwkProtector = new CountingJwkProtector(new JweJwkProtector("master-01", KeyGenerators.secureRandom(32).generateKey()));
        this.manageService = new JdbcJwkManageService(this.jdbcTemplate, this.jwkProtector);
    }

    @AfterEach
    void tearDown() {
        this.db.shutdown();
    }

    @Test
    void asymmetricJwkLifecycleSplitsPrivateAndPublicColumnsWithoutUnnecessaryDecryption() throws Exception {
        assertThat(this.manageService.getFingerprint()).isEqualTo(JwkUtils.EMPTY_FINGERPRINT);

        ECKey ecJwk = generateEcKey("ec-1", 1_700_000_000_000L);
        JwkMetadata created = this.manageService.saveJwk(new JwkEntry(ecJwk, JwkStatus.PENDING));
        assertThat(created.getKid()).isEqualTo("ec-1");
        assertThat(created.getKty()).isEqualTo("EC");
        assertThat(created.getAlg()).isEqualTo("ES256");
        assertThat(created.getUse()).isEqualTo("sig");
        assertThat(created.getHasPrivate()).isTrue();
        assertThat(created.getStatus()).isEqualTo(JwkStatus.PENDING);

        // Duplicate kid rejected
        assertThatThrownBy(() -> this.manageService.saveJwk(new JwkEntry(ecJwk, JwkStatus.PENDING)))
                .isInstanceOf(KeyAlreadyExistsException.class);

        // jwk column holds KEK-wrapped Encrypted JWK; public_jwk holds plaintext public JWK without private fields
        String storedJwk = this.jdbcTemplate.queryForObject(
                "SELECT jwk FROM crypto_jwk WHERE kid = ?", String.class, "ec-1");
        String storedPublicJwk = this.jdbcTemplate.queryForObject(
                "SELECT public_jwk FROM crypto_jwk WHERE kid = ?", String.class, "ec-1");
        JWEObject parsed = JWEObject.parse(storedJwk);
        assertThat(parsed.getHeader().getKeyID()).isEqualTo("master-01");
        assertThat(parsed.getHeader().getContentType()).isEqualTo(JweJwkProtector.CONTENT_TYPE_JWK_JSON);
        JWK parsedPublic = JWK.parse(storedPublicJwk);
        assertThat(parsedPublic.isPrivate()).isFalse();
        assertThat(parsedPublic.toJSONString()).isEqualTo(ecJwk.toPublicJWK().toJSONString());

        // Public-only key (e.g. external verification key) can hold ACTIVE lifecycle status with NULL jwk column
        ECKey publicOnlyKey = generateEcKey("ec-public-only", 1_700_000_010_000L).toPublicJWK();
        this.manageService.saveJwk(new JwkEntry(publicOnlyKey, JwkStatus.ACTIVE));
        String publicOnlyJwkCol = this.jdbcTemplate.queryForObject(
                "SELECT jwk FROM crypto_jwk WHERE kid = ?", String.class, "ec-public-only");
        String publicOnlyPubCol = this.jdbcTemplate.queryForObject(
                "SELECT public_jwk FROM crypto_jwk WHERE kid = ?", String.class, "ec-public-only");
        assertThat(publicOnlyJwkCol).isNull();
        assertThat(publicOnlyPubCol).isEqualTo(publicOnlyKey.toJSONString());

        // Reset unwrap counter and verify public reads, metadata reads, and status transitions perform ZERO private decryptions
        this.jwkProtector.resetUnwrapCount();
        assertThat(this.manageService.loadPublicJwkByKid("ec-1")).isNotNull().satisfies(j -> assertThat(j.isPrivate()).isFalse());
        assertThat(this.manageService.loadPublicJwkByKid("ec-public-only")).isNotNull().satisfies(j -> assertThat(j.isPrivate()).isFalse());
        assertThat(this.manageService.listPublicJwks()).hasSize(2).allSatisfy(j -> assertThat(j.isPrivate()).isFalse());
        assertThat(this.manageService.listJwks()).hasSize(2);
        assertThat(this.manageService.loadJwkByKid("ec-1")).isNotNull()
                .satisfies(m -> assertThat(m.getHasPrivate()).isTrue());
        assertThat(this.manageService.loadJwkByKid("ec-public-only")).isNotNull()
                .satisfies(m -> assertThat(m.getHasPrivate()).isFalse());
        // Public-only key supports lifecycle transitions orthogonally (ACTIVE -> DEPRECATED -> ACTIVE) with ZERO private decryptions
        this.manageService.updateJwk(new DefaultJwkMetadata("ES256", "ec-public-only", JwkStatus.DEPRECATED));
        assertThat(this.manageService.loadJwkByKid("ec-public-only")).isNotNull()
                .satisfies(m -> {
                    assertThat(m.getStatus()).isEqualTo(JwkStatus.DEPRECATED);
                    assertThat(m.getHasPrivate()).isFalse();
                });
        this.manageService.updateJwk(new DefaultJwkMetadata("ES256", "ec-public-only", JwkStatus.ACTIVE));
        String pendingFingerprint = this.manageService.getFingerprint();
        assertThat(this.jwkProtector.unwrapCount()).isZero();

        ManagedJwkRepository repository = new ManagedJwkRepository(this.manageService);
        // JwkRepository metadata reads delegate directly to metadata queries with ZERO private decryptions
        assertThat(repository.getMetadata("ec-1")).isNotNull()
                .satisfies(m -> assertThat(m.getHasPrivate()).isTrue());
        assertThat(repository.loadMetadata()).hasSize(2);
        assertThat(repository.loadMetadata("ES256")).hasSize(2);
        assertThat(this.jwkProtector.unwrapCount()).isZero();

        RepositoryJwkSource source = new RepositoryJwkSource(repository);
        JWKSelector anySelector = new JWKSelector(new JWKMatcher.Builder().build());

        // PENDING private key + ACTIVE public-only key: both published via public_jwk,
        // signingJwkSource excludes the public-only key (hasPrivateKey == false), ZERO private decryptions!
        List<JWK> publishedPending = source.get(anySelector, null);
        assertThat(publishedPending).hasSize(2).allSatisfy(j -> assertThat(j.isPrivate()).isFalse());
        assertThat(source.signingJwkSource().get(anySelector, null)).isEmpty();
        assertThat(this.jwkProtector.unwrapCount()).isZero();

        // Status-only patch PENDING -> ACTIVE computes fingerprint from public_jwk (ZERO private decryptions!)
        DefaultJwkMetadata patchStatus = new DefaultJwkMetadata();
        patchStatus.setKid("ec-1");
        patchStatus.setStatus(JwkStatus.ACTIVE);
        this.manageService.patchJwk(patchStatus);
        assertThat(this.jwkProtector.unwrapCount()).isZero();

        String activeFingerprint = this.manageService.getFingerprint();
        assertThat(activeFingerprint).isNotEqualTo(pendingFingerprint);

        // Reload now decrypts ONLY the 1 ACTIVE signing key; publication view still holds only public JWKs!
        source.reload();
        assertThat(this.jwkProtector.unwrapCount()).isEqualTo(1);
        assertThat(source.get(anySelector, null)).hasSize(2).allSatisfy(j -> assertThat(j.isPrivate()).isFalse());
        List<JWK> signingKeys = source.signingJwkSource().get(anySelector, null);
        assertThat(signingKeys).hasSize(1);
        assertThat(signingKeys.getFirst().getKeyID()).isEqualTo("ec-1");
        assertThat(signingKeys.getFirst().isPrivate()).isTrue();

        // Add another DEPRECATED key with private material: reload must STILL only decrypt the 1 ACTIVE key!
        ECKey deprecatedKey = generateEcKey("ec-deprecated", 1_700_000_020_000L);
        this.manageService.saveJwk(new JwkEntry(deprecatedKey, JwkStatus.DEPRECATED));
        this.jwkProtector.resetUnwrapCount();
        source.reload();
        assertThat(this.jwkProtector.unwrapCount()).isEqualTo(1);
        assertThat(source.get(anySelector, null)).hasSize(3).allSatisfy(j -> assertThat(j.isPrivate()).isFalse());
        assertThat(source.signingJwkSource().get(anySelector, null)).extracting(JWK::getKeyID).containsExactly("ec-1");

        // Transition ec-1 to RETIRED: zero private decryptions, withdrawn from both publication and signing
        this.jwkProtector.resetUnwrapCount();
        patchStatus.setStatus(JwkStatus.RETIRED);
        this.manageService.patchJwk(patchStatus);
        assertThat(this.jwkProtector.unwrapCount()).isZero();
        assertThat(this.manageService.loadPublicJwkByKid("ec-1")).isNull();

        source.reload();
        assertThat(this.jwkProtector.unwrapCount()).isZero();
        assertThat(source.get(anySelector, null)).extracting(JWK::getKeyID)
                .containsExactly("ec-deprecated", "ec-public-only");
        assertThat(source.signingJwkSource().get(anySelector, null)).isEmpty();

        // Full entry update (upsert path) replaces JWK material and metadata
        ECKey rotatedJwk = generateEcKey("ec-1", 1_700_000_060_000L);
        this.manageService.updateJwk(new JwkEntry(rotatedJwk, JwkStatus.ACTIVE));
        JwkEntry reloaded = this.manageService.loadJwkEntryByKid("ec-1");
        assertThat(reloaded).isNotNull();
        assertThat(reloaded.status()).isEqualTo(JwkStatus.ACTIVE);
        assertThat(reloaded.jwk().toJSONString()).isEqualTo(rotatedJwk.toJSONString());

        // Delete and missing-kid errors
        this.manageService.deleteJwk("ec-1");
        this.manageService.deleteJwk("ec-public-only");
        this.manageService.deleteJwk("ec-deprecated");
        assertThat(this.manageService.loadJwkByKid("ec-1")).isNull();
        assertThat(this.manageService.listJwks()).isEmpty();
        assertThat(this.manageService.getFingerprint()).isEqualTo(JwkUtils.EMPTY_FINGERPRINT);

        assertThatThrownBy(() -> this.manageService.deleteJwk("ec-1"))
                .isInstanceOf(KeyNotFoundException.class);
        assertThatThrownBy(() -> this.manageService.patchJwk(patchStatus))
                .isInstanceOf(KeyNotFoundException.class);
    }

    @Test
    void symmetricDekStoresNullPublicJwkAndSupportsCachingSeedingAndStatusTransitions() {
        AtomicLong fakeNanos = new AtomicLong(0L);
        Ticker fakeTicker = new Ticker() {
            @Override
            public long read() {
                return fakeNanos.get();
            }
        };

        byte[] seedBytes = KeyGenerators.secureRandom(32).generateKey();
        JwkEntry seedEntry = new JwkEntry("A256GCM", "dek-seed", seedBytes, JwkStatus.ACTIVE);
        ManagedJwkRepository repo = new ManagedJwkRepository(
                this.manageService, List.of(seedEntry), SeedMode.INSERT_IF_ABSENT,
                Duration.ofSeconds(5), 100L, fakeTicker);

        // Symmetric key has encrypted jwk column and NULL public_jwk column
        String storedPublicJwk = this.jdbcTemplate.queryForObject(
                "SELECT public_jwk FROM crypto_jwk WHERE kid = ?", String.class, "dek-seed");
        assertThat(storedPublicJwk).isNull();
        assertThat(repo.getPublicJwk("dek-seed")).isNull();
        assertThat(repo.loadPublicJwks()).isEmpty();

        byte[] dek128Material = KeyGenerators.secureRandom(16).generateKey();
        JwkMetadata generated = this.manageService.saveJwk(new JwkEntry("A128GCM", "dek-128", dek128Material));
        assertThat(generated.getKty()).isEqualTo("oct");
        assertThat(generated.getAlg()).isEqualTo("A128GCM");
        assertThat(generated.getUse()).isEqualTo("enc");
        assertThat(generated.getHasPrivate()).isTrue();
        assertThat(this.manageService.listJwks("A256GCM")).extracting(JwkMetadata::getKid).containsExactly("dek-seed");
        assertThat(this.manageService.listJwks("A128GCM")).extracting(JwkMetadata::getKid).containsExactly("dek-128");
        assertThat(this.manageService.listJwks()).hasSize(2);

        JweTextEncryptor encryptor = new JweTextEncryptor(repo, "dek-seed");
        String ciphertext = encryptor.encrypt("hello-world");
        assertThat(encryptor.decrypt(ciphertext)).isEqualTo("hello-world");

        // Transition dek-seed to DEPRECATED: cached until TTL expires, then decrypt-only
        this.manageService.updateJwk(new DefaultJwkMetadata("A256GCM", "dek-seed", JwkStatus.DEPRECATED));
        assertThat(encryptor.encrypt("still-cached")).isNotBlank();

        fakeNanos.addAndGet(Duration.ofSeconds(6).toNanos());
        assertThat(encryptor.decrypt(ciphertext)).isEqualTo("hello-world");
        assertThatThrownBy(() -> encryptor.encrypt("blocked-after-deprecate"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("DEPRECATED");

        // INSERT_IF_ABSENT restart must NOT overwrite DEPRECATED status back to ACTIVE
        new ManagedJwkRepository(this.manageService, List.of(seedEntry), SeedMode.INSERT_IF_ABSENT);
        JwkMetadata preserved = this.manageService.loadJwkByKid("dek-seed");
        assertThat(preserved).isNotNull();
        assertThat(preserved.getStatus()).isEqualTo(JwkStatus.DEPRECATED);

        // Cross-algorithm seed collision fails fast
        JwkEntry wrongAlgSeed = new JwkEntry("A128GCM", "dek-seed", KeyGenerators.secureRandom(16).generateKey());
        assertThatThrownBy(() -> new ManagedJwkRepository(
                this.manageService, List.of(wrongAlgSeed), SeedMode.INSERT_IF_ABSENT))
                .isInstanceOf(KeyAlreadyExistsException.class);

        // UPSERT mode overwrites existing row
        new ManagedJwkRepository(this.manageService, List.of(seedEntry), SeedMode.UPSERT);
        assertThat(this.manageService.loadJwkByKid("dek-seed").getStatus()).isEqualTo(JwkStatus.ACTIVE);
    }

    @Test
    void supportsCustomTableNameAntiTransplantationAndExplicitKekRewrapSkippingPublicOnly() throws Exception {
        this.jdbcTemplate.execute("""
                CREATE TABLE oauth2_jwk (
                    kid           VARCHAR(128) NOT NULL,
                    kty           VARCHAR(16)  NOT NULL,
                    alg           VARCHAR(64)  NOT NULL,
                    key_use       VARCHAR(16)  NULL,
                    iat           TIMESTAMP    NOT NULL,
                    status        VARCHAR(32)  NOT NULL,
                    jwk           TEXT         NULL,
                    public_jwk    TEXT         NULL,
                    fingerprint   BLOB         NOT NULL,
                    created_date  TIMESTAMP    NOT NULL,
                    modified_date TIMESTAMP    NOT NULL,
                    PRIMARY KEY (kid)
                )
                """);

        byte[] masterV1 = KeyGenerators.secureRandom(32).generateKey();
        byte[] masterV2 = KeyGenerators.secureRandom(32).generateKey();

        JdbcJwkManageService v1Service = new JdbcJwkManageService(
                this.jdbcTemplate, new JweJwkProtector("m1", masterV1), "oauth2_jwk");
        ECKey jwk = generateEcKey("oauth2-ec-1", 1_700_000_000_000L);
        ECKey publicOnly = generateEcKey("oauth2-pub-1", 1_700_000_001_000L).toPublicJWK();
        v1Service.saveJwk(new JwkEntry(jwk, JwkStatus.ACTIVE));
        v1Service.saveJwk(new JwkEntry(publicOnly, JwkStatus.DEPRECATED));
        String fpBefore = v1Service.getFingerprint();

        JwkRepository dualMasters = InMemoryJwkRepository.builder()
                .addKey(JweJwkProtector.MASTER_KEY_ALGORITHM, "m1", masterV1)
                .addKey(JweJwkProtector.MASTER_KEY_ALGORITHM, "m2", masterV2)
                .build();
        JdbcJwkManageService v2Service = new JdbcJwkManageService(
                this.jdbcTemplate, new JweJwkProtector(dualMasters, "m2"), "oauth2_jwk");

        // Only the 1 row with private jwk envelope is re-wrapped; public-only row (jwk IS NULL) is skipped
        assertThat(v2Service.rewrapJwks()).isEqualTo(1);
        assertThat(v2Service.rewrapJwks()).isEqualTo(0);
        assertThat(v2Service.getFingerprint()).isEqualTo(fpBefore);

        String storedJwk = this.jdbcTemplate.queryForObject(
                "SELECT jwk FROM oauth2_jwk WHERE kid = ?", String.class, "oauth2-ec-1");
        assertThat(JWEObject.parse(storedJwk).getHeader().getKeyID()).isEqualTo("m2");

        // After rewrap, m1 can be dropped
        JdbcJwkManageService v2OnlyService = new JdbcJwkManageService(
                this.jdbcTemplate, new JweJwkProtector("m2", masterV2), "oauth2_jwk");
        JwkEntry loaded = v2OnlyService.loadJwkEntryByKid("oauth2-ec-1");
        assertThat(loaded).isNotNull();
        assertThat(loaded.jwk().toJSONString()).isEqualTo(jwk.toJSONString());

        // Transplanting wrapped jwk onto a different kid row fails inner JWK metadata check
        this.jdbcTemplate.update(
                "UPDATE oauth2_jwk SET kid = ? WHERE kid = ?", "transplanted-kid", "oauth2-ec-1");
        assertThatThrownBy(() -> v2OnlyService.loadJwkEntryByKid("transplanted-kid"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Encrypted JWK metadata mismatch");
        assertThatThrownBy(() -> v2OnlyService.loadPublicJwkByKid("transplanted-kid"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("public_jwk metadata mismatch");
    }

    @Test
    void generateJwkRequiresAlgAndPersistsSymmetricAndAsymmetricKeys() throws Exception {
        // Missing spec or blank alg is rejected
        assertThatThrownBy(() -> this.manageService.generateJwk(null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> this.manageService.generateJwk(new DefaultJwkMetadata()))
                .isInstanceOf(IllegalArgumentException.class);

        // Symmetric with auto-generated kid and default ACTIVE status
        JwkMetadata autoSym = this.manageService.generateJwk(
                new DefaultJwkMetadata("A256GCM", null, null));
        assertThat(autoSym.getKid()).isNotBlank();
        assertThat(autoSym.getKty()).isEqualTo("oct");
        assertThat(autoSym.getAlg()).isEqualTo("A256GCM");
        assertThat(autoSym.getUse()).isEqualTo("enc");
        assertThat(autoSym.getHasPrivate()).isTrue();
        assertThat(autoSym.getStatus()).isEqualTo(JwkStatus.ACTIVE);
        assertThat(autoSym.getFingerprint()).isNotBlank();

        // Explicit symmetric spec
        JwkMetadata explicitSym = this.manageService.generateJwk(
                new DefaultJwkMetadata("A128GCM", "sym-gen-1", JwkStatus.ACTIVE));
        assertThat(explicitSym.getKid()).isEqualTo("sym-gen-1");
        assertThat(explicitSym.getKty()).isEqualTo("oct");
        assertThat(explicitSym.getAlg()).isEqualTo("A128GCM");
        assertThat(this.jdbcTemplate.queryForObject(
                "SELECT public_jwk FROM crypto_jwk WHERE kid = ?", String.class, "sym-gen-1")).isNull();

        // Duplicate kid rejected with KeyAlreadyExistsException
        assertThatThrownBy(() -> this.manageService.generateJwk(
                new DefaultJwkMetadata("A128GCM", "sym-gen-1", JwkStatus.ACTIVE)))
                .isInstanceOf(KeyAlreadyExistsException.class);

        // Asymmetric ES256 and RS256 split encrypted jwk and plaintext public_jwk
        JwkMetadata ecGenerated = this.manageService.generateJwk(
                new DefaultJwkMetadata("ES256", "ec-gen-1", JwkStatus.PENDING));
        assertThat(ecGenerated.getKid()).isEqualTo("ec-gen-1");
        assertThat(ecGenerated.getKty()).isEqualTo("EC");
        assertThat(ecGenerated.getAlg()).isEqualTo("ES256");
        assertThat(ecGenerated.getUse()).isEqualTo("sig");
        assertThat(ecGenerated.getHasPrivate()).isTrue();
        assertThat(ecGenerated.getStatus()).isEqualTo(JwkStatus.PENDING);
        String storedEcPublic = this.jdbcTemplate.queryForObject(
                "SELECT public_jwk FROM crypto_jwk WHERE kid = ?", String.class, "ec-gen-1");
        assertThat(storedEcPublic).isNotBlank();
        assertThat(JWK.parse(storedEcPublic).isPrivate()).isFalse();

        JwkMetadata rsaGenerated = this.manageService.generateJwk(
                new DefaultJwkMetadata("RS256", "rsa-gen-1", JwkStatus.PENDING));
        assertThat(rsaGenerated.getKty()).isEqualTo("RSA");
        assertThat(rsaGenerated.getAlg()).isEqualTo("RS256");
        assertThat(rsaGenerated.getUse()).isEqualTo("sig");

        // Disallowed initial status and unsupported algorithm rejected
        assertThatThrownBy(() -> this.manageService.generateJwk(
                new DefaultJwkMetadata("A256GCM", "bad-retired", JwkStatus.RETIRED)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> this.manageService.generateJwk(
                new DefaultJwkMetadata("UNKNOWN_ALG", "bad-alg", JwkStatus.ACTIVE)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private static ECKey generateEcKey(String kid, long issueTimeMillis) throws Exception {
        return new ECKeyGenerator(Curve.P_256)
                .keyID(kid)
                .algorithm(JWSAlgorithm.ES256)
                .keyUse(KeyUse.SIGNATURE)
                .issueTime(new Date(issueTimeMillis))
                .generate();
    }

    private static final class CountingJwkProtector implements JwkProtector {

        private final JwkProtector delegate;
        private final AtomicInteger unwrapCalls = new AtomicInteger();

        private CountingJwkProtector(JwkProtector delegate) {
            this.delegate = delegate;
        }

        int unwrapCount() {
            return this.unwrapCalls.get();
        }

        void resetUnwrapCount() {
            this.unwrapCalls.set(0);
        }

        @Override
        public String wrap(JWK jwk) {
            return this.delegate.wrap(jwk);
        }

        @Override
        public JWK unwrap(String wrappedJwk) {
            this.unwrapCalls.incrementAndGet();
            return this.delegate.unwrap(wrappedJwk);
        }

        @Override
        public boolean needsRewrap(String wrappedJwk) {
            return this.delegate.needsRewrap(wrappedJwk);
        }
    }
}

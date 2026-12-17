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
package org.eulerframework.security.crypto.jdbc;

import com.google.common.base.Ticker;
import com.nimbusds.jose.EncryptionMethod;
import com.nimbusds.jose.JWEObject;
import org.eulerframework.security.crypto.CryptoKey;
import org.eulerframework.security.crypto.DataCipher;
import org.eulerframework.security.crypto.DefaultCryptoKey;
import org.eulerframework.security.crypto.IllegalKeyStateTransitionException;
import org.eulerframework.security.crypto.InMemoryKeyRepository;
import org.eulerframework.security.crypto.JweDataCipher;
import org.eulerframework.security.crypto.JweKeyProtector;
import org.eulerframework.security.crypto.KeyAlreadyExistsException;
import org.eulerframework.security.crypto.KeyEntry;
import org.eulerframework.security.crypto.KeyMaterialLoader;
import org.eulerframework.security.crypto.KeyProtector;
import org.eulerframework.security.crypto.KeyStatus;
import org.eulerframework.security.crypto.ManagedKeyRepository;
import org.eulerframework.security.crypto.PrimaryKeyAlreadyExistsException;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.support.TransactionTemplate;

import java.text.ParseException;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class JdbcKeyManageServiceAndManagedRepositoryTest {

    private static final String DEFAULT_ALG = JweDataCipher.DEFAULT_ALGORITHM;
    private static final String SECOND_ALGORITHM = EncryptionMethod.A128GCM.getName();

    private JdbcTemplate jdbcTemplate;
    private TransactionTemplate transactionTemplate;
    private KeyProtector keyProtector;

    @BeforeEach
    void setUp() {
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
                "jdbc:h2:mem:crypto_test_" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1",
                "sa",
                "");
        new ResourceDatabasePopulator(
                new ClassPathResource("org/eulerframework/security/crypto/jdbc/crypto-key-schema.sql"))
                .execute(dataSource);

        this.jdbcTemplate = new JdbcTemplate(dataSource);
        this.transactionTemplate = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        this.keyProtector = new JweKeyProtector("master-01", KeyMaterialLoader.generateKey());
    }

    @Test
    void inMemoryKeyRepositoryEnforcesGlobalKidUniquenessAndPerAlgorithmPrimary() {
        byte[] k1 = KeyMaterialLoader.generateKey();
        byte[] k2 = KeyMaterialLoader.generateKey();
        byte[] k3 = KeyMaterialLoader.generateKey();
        byte[] k4 = KeyMaterialLoader.generateKey(16);

        assertThatThrownBy(() -> new KeyEntry(DEFAULT_ALG, "bad", k1, KeyStatus.DISABLED, true))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("ACTIVE");

        // Same kid across DIFFERENT algorithms must fail
        assertThatThrownBy(() -> new InMemoryKeyRepository(List.of(
                new KeyEntry(DEFAULT_ALG, "shared-kid", k1, KeyStatus.ACTIVE, true),
                new KeyEntry(SECOND_ALGORITHM, "shared-kid", k4, KeyStatus.ACTIVE, true)
        ))).isInstanceOf(KeyAlreadyExistsException.class);

        // Distinct kids across two algorithms, each with its own primary=true, succeeds
        InMemoryKeyRepository repo = new InMemoryKeyRepository(List.of(
                new KeyEntry(DEFAULT_ALG, "aes256-k1", k1, KeyStatus.ACTIVE, true),
                new KeyEntry(DEFAULT_ALG, "aes256-k2", k2, KeyStatus.ACTIVE, false),
                new KeyEntry(DEFAULT_ALG, "aes256-k3", k3, KeyStatus.DISABLED, false),
                new KeyEntry(SECOND_ALGORITHM, "aes128-k1", k4, KeyStatus.ACTIVE, true)
        ));

        assertThat(repo.getPrimaryKey(DEFAULT_ALG).kid()).isEqualTo("aes256-k1");
        assertThat(repo.getPrimaryKey(SECOND_ALGORITHM).kid()).isEqualTo("aes128-k1");

        KeyEntry secondaryActive = repo.getKey("aes256-k2");
        assertThat(secondaryActive.status()).isEqualTo(KeyStatus.ACTIVE);
        assertThat(secondaryActive.primary()).isFalse();

        // Cross-algorithm confusion is rejected by getKey(expectedAlg, kid)
        assertThatThrownBy(() -> repo.getKey(DEFAULT_ALG, "aes128-k1"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(SECOND_ALGORITHM);

        assertThatThrownBy(() -> repo.getKey("aes256-k3"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("DISABLED");
    }

    @Test
    void jdbcSeparatesCryptoKeyDtoFromRuntimeKeyEntryAndEnforcesPerAlgorithmPrimary() {
        JdbcKeyManageService service = new JdbcKeyManageService(
                this.jdbcTemplate, this.transactionTemplate, this.keyProtector);

        CryptoKey a256Primary = service.generateKey(DEFAULT_ALG, "a256-01", true);
        CryptoKey a128Primary = service.generateKey(SECOND_ALGORITHM, "a128-01", true);

        assertThat(a256Primary.getPrimary()).isTrue();
        assertThat(a128Primary.getPrimary()).isTrue();
        assertThat(Objects.requireNonNull(service.loadKeyEntryByKid("a128-01")).material()).hasSize(16);
        assertThat(Objects.requireNonNull(service.loadPrimaryKeyEntry(DEFAULT_ALG)).kid()).isEqualTo("a256-01");
        assertThat(Objects.requireNonNull(service.loadPrimaryKeyEntry(SECOND_ALGORITHM)).kid()).isEqualTo("a128-01");

        // reloadKeyEntry hydrates DTO metadata cleanly
        DefaultCryptoKey reloaded = new DefaultCryptoKey();
        reloaded.reloadKeyEntry(Objects.requireNonNull(service.loadKeyEntryByKid("a256-01")));
        assertThat(reloaded).isEqualTo(new DefaultCryptoKey(DEFAULT_ALG, "a256-01", KeyStatus.ACTIVE, true));

        // Reusing an existing kid under a DIFFERENT algorithm is rejected
        assertThatThrownBy(() -> service.generateKey(SECOND_ALGORITHM, "a256-01", false))
                .isInstanceOf(KeyAlreadyExistsException.class)
                .hasMessageContaining("a256-01");

        // Promoting a new key in SECOND_ALGORITHM via patchKey(CryptoKey) does NOT touch A256GCM's primary
        service.generateKey(SECOND_ALGORITHM, "a128-02", false);
        service.patchKey(patchDto("a128-02", null, true));
        assertThat(Objects.requireNonNull(service.loadPrimaryKeyEntry(SECOND_ALGORITHM)).kid()).isEqualTo("a128-02");
        assertThat(Objects.requireNonNull(service.loadKeyByKid("a128-01")).getPrimary()).isFalse();
        assertThat(Objects.requireNonNull(service.loadPrimaryKeyEntry(DEFAULT_ALG)).kid()).isEqualTo("a256-01");

        // updateKey(CryptoKey) applies full-overwrite semantics and rejects algorithm mutations
        DefaultCryptoKey badAlgUpdate = new DefaultCryptoKey(DEFAULT_ALG, "a128-01", KeyStatus.DISABLED, false);
        assertThatThrownBy(() -> service.updateKey(badAlgUpdate))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("immutable");

        DefaultCryptoKey disableOld = new DefaultCryptoKey(null, "a128-01", KeyStatus.DISABLED, null);
        service.updateKey(disableOld);
        assertThat(Objects.requireNonNull(service.loadKeyByKid("a128-01")).getStatus()).isEqualTo(KeyStatus.DISABLED);
        assertThat(Objects.requireNonNull(service.loadKeyByKid("a128-01")).getPrimary()).isFalse();
    }

    @Test
    void managedKeyRepositorySeedsInsertIfAbsentAndRejectsConflictingSeeds() throws ParseException {
        byte[] seedMaterial = KeyMaterialLoader.generateKey();
        KeyEntry seedV0 = new KeyEntry(DEFAULT_ALG, "euler-00", seedMaterial, KeyStatus.ACTIVE, true);
        ManualTicker ticker = new ManualTicker();

        JdbcKeyManageService service1 = new JdbcKeyManageService(
                this.jdbcTemplate, this.transactionTemplate, this.keyProtector);
        ManagedKeyRepository firstBoot = new ManagedKeyRepository(
                service1, List.of(seedV0), Duration.ofSeconds(5), ManagedKeyRepository.DEFAULT_MAXIMUM_CACHE_SIZE, ticker);

        assertThat(firstBoot.getPrimaryKey(DEFAULT_ALG).kid()).isEqualTo("euler-00");

        String rawColumn = this.jdbcTemplate.queryForObject(
                "SELECT wrapped_material FROM crypto_key WHERE kid = 'euler-00'", String.class);
        assertThat(rawColumn).isNotNull();
        assertThat(rawColumn).doesNotContain(Base64.getUrlEncoder().withoutPadding().encodeToString(seedMaterial));
        assertThat(JWEObject.parse(rawColumn).getHeader().getKeyID()).isEqualTo("master-01");

        // Admin generates euler-01 (ACTIVE, primary=false) and promotes it to primary=true
        service1.generateKey(DEFAULT_ALG, "euler-01", false);
        service1.patchKey(patchDto("euler-01", null, true));

        // Within Guava cache TTL (5s), cached primary is still euler-00; after TTL expires, euler-01 is loaded automatically
        assertThat(firstBoot.getPrimaryKey(DEFAULT_ALG).kid()).isEqualTo("euler-00");
        ticker.advance(Duration.ofSeconds(6));
        assertThat(firstBoot.getPrimaryKey(DEFAULT_ALG).kid()).isEqualTo("euler-01");

        CryptoKey oldKey = service1.loadKeyByKid("euler-00");
        assertThat(oldKey).isNotNull();
        assertThat(oldKey.getStatus()).isEqualTo(KeyStatus.ACTIVE);
        assertThat(oldKey.getPrimary()).isFalse();

        // Normal restart with the original seed (euler-00 already in DB with same alg) skips it cleanly
        JdbcKeyManageService service2 = new JdbcKeyManageService(
                this.jdbcTemplate, this.transactionTemplate, this.keyProtector);
        ManagedKeyRepository secondBoot = new ManagedKeyRepository(service2, List.of(seedV0));
        assertThat(secondBoot.getPrimaryKey(DEFAULT_ALG).kid()).isEqualTo("euler-01");
        assertThat(Objects.requireNonNull(service2.loadKeyByKid("euler-00")).getPrimary()).isFalse();
        assertThat(Objects.requireNonNull(service2.loadKeyByKid("euler-00")).getStatus()).isEqualTo(KeyStatus.ACTIVE);

        // Seed colliding on kid with a DIFFERENT algorithm fails fast!
        KeyEntry crossAlgKidCollision = new KeyEntry(
                SECOND_ALGORITHM, "euler-00", KeyMaterialLoader.generateKey(16), KeyStatus.ACTIVE, true);
        assertThatThrownBy(() -> new ManagedKeyRepository(service2, List.of(crossAlgKidCollision)))
                .isInstanceOf(KeyAlreadyExistsException.class)
                .hasMessageContaining("euler-00");

        // Brand-new seed with primary=true when DB already has a primary for that alg fails fast!
        KeyEntry conflictingNewPrimarySeed = new KeyEntry(
                DEFAULT_ALG, "legacy-import", KeyMaterialLoader.generateKey(), KeyStatus.ACTIVE, true);
        assertThatThrownBy(() -> new ManagedKeyRepository(service2, List.of(seedV0, conflictingNewPrimarySeed)))
                .isInstanceOf(PrimaryKeyAlreadyExistsException.class)
                .hasMessageContaining("euler-01");
        assertThat(service2.loadKeyByKid("legacy-import")).isNull();

        // Brand-new seed with primary=false succeeds
        KeyEntry nonPrimarySeed = new KeyEntry(
                DEFAULT_ALG, "legacy-import", KeyMaterialLoader.generateKey(), KeyStatus.ACTIVE, false);
        ManagedKeyRepository thirdBoot = new ManagedKeyRepository(service2, List.of(seedV0, nonPrimarySeed));
        assertThat(thirdBoot.getPrimaryKey(DEFAULT_ALG).kid()).isEqualTo("euler-01");
        assertThat(Objects.requireNonNull(service2.loadKeyByKid("legacy-import")).getPrimary()).isFalse();
        assertThat(Objects.requireNonNull(service2.loadKeyByKid("legacy-import")).getStatus()).isEqualTo(KeyStatus.ACTIVE);
    }

    @Test
    void enforcesMultipleActiveSinglePrimaryInvariantsAndGuavaTtlExpiration() throws ParseException {
        ManualTicker ticker = new ManualTicker();
        Duration ttl = Duration.ofSeconds(5);
        JdbcKeyManageService service = new JdbcKeyManageService(
                this.jdbcTemplate, this.transactionTemplate, this.keyProtector);
        ManagedKeyRepository repo = new ManagedKeyRepository(
                service, null, ttl, ManagedKeyRepository.DEFAULT_MAXIMUM_CACHE_SIZE, ticker);
        DataCipher cipher = new JweDataCipher(repo);

        // Missing primary is not negative-cached: creating k1 afterwards works immediately
        assertThatThrownBy(() -> cipher.encrypt("before-any-key"))
                .isInstanceOf(IllegalStateException.class);

        CryptoKey k1 = service.generateKey(DEFAULT_ALG, "k1", true);
        assertThat(k1.getStatus()).isEqualTo(KeyStatus.ACTIVE);
        assertThat(k1.getPrimary()).isTrue();

        String ctUnderK1 = cipher.encrypt("secret-v1");
        assertThat(JWEObject.parse(ctUnderK1).getHeader().getKeyID()).isEqualTo("k1");

        assertThatThrownBy(() -> service.generateKey(DEFAULT_ALG, "k1", false))
                .isInstanceOf(KeyAlreadyExistsException.class);
        assertThatThrownBy(() -> service.generateKey(DEFAULT_ALG, "k-dup-primary", true))
                .isInstanceOf(PrimaryKeyAlreadyExistsException.class)
                .hasMessageContaining("k1");

        // Primary key cannot have primary cleared directly, be disabled, or be deleted
        assertThatThrownBy(() -> service.patchKey(patchDto("k1", null, false)))
                .isInstanceOf(IllegalKeyStateTransitionException.class);
        assertThatThrownBy(() -> service.patchKey(patchDto("k1", KeyStatus.DISABLED, null)))
                .isInstanceOf(IllegalKeyStateTransitionException.class);
        assertThatThrownBy(() -> service.deleteKey("k1"))
                .isInstanceOf(IllegalKeyStateTransitionException.class);

        // Generate k2 (ACTIVE, primary=false), then promote k2 to primary=true
        CryptoKey k2 = service.generateKey(DEFAULT_ALG, "k2", false);
        assertThat(k2.getStatus()).isEqualTo(KeyStatus.ACTIVE);
        assertThat(k2.getPrimary()).isFalse();

        service.patchKey(patchDto("k2", null, true));
        assertThat(Objects.requireNonNull(service.loadKeyByKid("k2")).getPrimary()).isTrue();
        assertThat(Objects.requireNonNull(service.loadKeyByKid("k1")).getPrimary()).isFalse();
        assertThat(Objects.requireNonNull(service.loadKeyByKid("k1")).getStatus()).isEqualTo(KeyStatus.ACTIVE);

        // Advance Guava Ticker past TTL -> primary automatically rotates to k2
        ticker.advance(Duration.ofSeconds(6));
        String ctUnderK2 = cipher.encrypt("secret-v2");
        assertThat(JWEObject.parse(ctUnderK2).getHeader().getKeyID()).isEqualTo("k2");
        assertThat(cipher.decrypt(ctUnderK1)).isEqualTo("secret-v1");

        // Disable k1 -> rejected once Guava cache entry expires; promoting DISABLED directly is rejected
        service.patchKey(patchDto("k1", KeyStatus.DISABLED, null));
        ticker.advance(Duration.ofSeconds(6));
        assertThatThrownBy(() -> cipher.decrypt(ctUnderK1))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("DISABLED");
        assertThatThrownBy(() -> service.patchKey(patchDto("k1", null, true)))
                .isInstanceOf(IllegalKeyStateTransitionException.class);

        // Re-enable k1 -> decryption recovers once TTL elapses
        service.patchKey(patchDto("k1", KeyStatus.ACTIVE, null));
        ticker.advance(Duration.ofSeconds(6));
        assertThat(cipher.decrypt(ctUnderK1)).isEqualTo("secret-v1");

        // Disable and delete k1
        service.patchKey(patchDto("k1", KeyStatus.DISABLED, null));
        service.deleteKey("k1");
        ticker.advance(Duration.ofSeconds(6));
        assertThat(service.loadKeyByKid("k1")).isNull();
        assertThatThrownBy(() -> cipher.decrypt(ctUnderK1))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("No key registered");
        assertThat(cipher.decrypt(ctUnderK2)).isEqualTo("secret-v2");
    }

    @Test
    void crossNodeUnknownKidLoadsOnDemandViaGuavaLoadingCacheWithoutWaitingForTtl() throws ParseException {
        ManualTicker tickerA = new ManualTicker();
        ManualTicker tickerB = new ManualTicker();

        JdbcKeyManageService serviceA = new JdbcKeyManageService(
                this.jdbcTemplate, this.transactionTemplate, this.keyProtector);
        ManagedKeyRepository repoA = new ManagedKeyRepository(
                serviceA, null, Duration.ofMinutes(10), ManagedKeyRepository.DEFAULT_MAXIMUM_CACHE_SIZE, tickerA);

        JdbcKeyManageService serviceB = new JdbcKeyManageService(
                this.jdbcTemplate, this.transactionTemplate, this.keyProtector);
        ManagedKeyRepository repoB = new ManagedKeyRepository(
                serviceB, null, Duration.ofMinutes(10), ManagedKeyRepository.DEFAULT_MAXIMUM_CACHE_SIZE, tickerB);

        serviceA.generateKey(DEFAULT_ALG, "initial", true);
        DataCipher cipherA = new JweDataCipher(repoA);
        DataCipher cipherB = new JweDataCipher(repoB);

        // Warm up both nodes' caches with "initial"
        assertThat(cipherB.decrypt(cipherA.encrypt("warmup"))).isEqualTo("warmup");

        // Node B mints a new key and promotes it; advance Node B's ticker so Node B writes with the new key
        serviceB.generateKey(DEFAULT_ALG, "minted-on-node-b", false);
        serviceB.patchKey(patchDto("minted-on-node-b", null, true));
        tickerB.advance(Duration.ofMinutes(11));
        String ciphertextFromNodeB = cipherB.encrypt("cross-node-payload");
        assertThat(JWEObject.parse(ciphertextFromNodeB).getHeader().getKeyID()).isEqualTo("minted-on-node-b");

        // Node A's ticker has NOT advanced at all (0ns elapsed out of 10min TTL),
        // yet "minted-on-node-b" is a natural Guava LoadingCache miss in keyByKidCache and loads immediately!
        assertThat(cipherA.decrypt(ciphertextFromNodeB)).isEqualTo("cross-node-payload");
    }

    @Test
    void explicitRewrapKeysMigratesActiveAndDisabledDeksAllowingOldKekRetirement() {
        byte[] masterM1 = KeyMaterialLoader.generateKey();
        byte[] masterM2 = KeyMaterialLoader.generateKey();

        // Phase 1: create DEKs (one ACTIVE primary, one DISABLED) under KEK m1
        JdbcKeyManageService phase1Service = new JdbcKeyManageService(
                this.jdbcTemplate, this.transactionTemplate, new JweKeyProtector("m1", masterM1));
        phase1Service.generateKey(DEFAULT_ALG, "dek-primary", true);
        phase1Service.generateKey(DEFAULT_ALG, "dek-disabled", false);
        phase1Service.patchKey(patchDto("dek-disabled", KeyStatus.DISABLED, null));

        DataCipher phase1Cipher = new JweDataCipher(new ManagedKeyRepository(phase1Service));
        String historicalCiphertext = phase1Cipher.encrypt("kek-rotation-payload");

        // Phase 2: roll out m1 (non-primary) + m2 (primary), mint dek-fresh (already under m2), then explicitly rewrap
        KeyProtector dualKekProtector = new JweKeyProtector(InMemoryKeyRepository.builder()
                .addKey(JweKeyProtector.MASTER_KEY_ALGORITHM, "m1", masterM1, KeyStatus.ACTIVE, false)
                .addKey(JweKeyProtector.MASTER_KEY_ALGORITHM, "m2", masterM2, KeyStatus.ACTIVE, true)
                .build());
        JdbcKeyManageService phase2Service = new JdbcKeyManageService(
                this.jdbcTemplate, this.transactionTemplate, dualKekProtector);
        phase2Service.generateKey(DEFAULT_ALG, "dek-fresh", false);

        // Only dek-primary and dek-disabled (2 rows) were wrapped under m1; dek-fresh is already under m2
        assertThat(phase2Service.rewrapKeys()).isEqualTo(2);
        // Idempotent second call re-wraps 0 rows
        assertThat(phase2Service.rewrapKeys()).isZero();

        // Phase 3: retire and remove m1 completely — all 3 DEKs unwrap cleanly with ONLY m2!
        JdbcKeyManageService phase3Service = new JdbcKeyManageService(
                this.jdbcTemplate, this.transactionTemplate, new JweKeyProtector("m2", masterM2));
        assertThat(phase3Service.listKeys(null)).hasSize(3);
        KeyEntry unwrappedDisabled = Objects.requireNonNull(phase3Service.loadKeyEntryByKid("dek-disabled"));
        assertThat(unwrappedDisabled.status()).isEqualTo(KeyStatus.DISABLED);
        assertThat(unwrappedDisabled.material()).hasSize(32);

        DataCipher phase3Cipher = new JweDataCipher(new ManagedKeyRepository(phase3Service));
        assertThat(phase3Cipher.decrypt(historicalCiphertext)).isEqualTo("kek-rotation-payload");
    }

    private static DefaultCryptoKey patchDto(String kid,
                                             @Nullable KeyStatus status,
                                             @Nullable Boolean primary) {
        DefaultCryptoKey dto = new DefaultCryptoKey();
        dto.setKid(kid);
        dto.setStatus(status);
        dto.setPrimary(primary);
        return dto;
    }

    private static final class ManualTicker extends Ticker {

        private final AtomicLong nanos = new AtomicLong(0L);

        @Override
        public long read() {
            return this.nanos.get();
        }

        void advance(Duration duration) {
            this.nanos.addAndGet(duration.toNanos());
        }
    }
}

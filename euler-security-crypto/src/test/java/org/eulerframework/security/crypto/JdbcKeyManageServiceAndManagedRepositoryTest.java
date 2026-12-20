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
package org.eulerframework.security.crypto;

import com.google.common.base.Ticker;
import com.nimbusds.jose.EncryptionMethod;
import com.nimbusds.jose.JOSEObject;
import com.nimbusds.jose.JWEObject;
import com.nimbusds.jose.PlainObject;
import org.eulerframework.security.crypto.setting.SettingDataEncryptionManageService;
import org.eulerframework.setting.DefaultSettingService;
import org.eulerframework.setting.JacksonSettingSerializer;
import org.eulerframework.setting.JdbcSettingStore;
import org.eulerframework.setting.LocalSettingChangeNotifier;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

import java.text.ParseException;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class JdbcKeyManageServiceAndManagedRepositoryTest {

    private static final String DEFAULT_ALG = JweDataCipher.DEFAULT_ALGORITHM;
    private static final String SECOND_ALGORITHM = EncryptionMethod.A128GCM.getName();

    private JdbcTemplate jdbcTemplate;
    private KeyProtector keyProtector;

    @BeforeEach
    void setUp() {
        DriverManagerDataSource dataSource = new DriverManagerDataSource(
                "jdbc:h2:mem:crypto_test_" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1",
                "sa",
                "");
        new ResourceDatabasePopulator(
                new ClassPathResource("org/eulerframework/security/crypto/crypto-key-schema.sql"),
                new ClassPathResource("org/eulerframework/setting/sys-setting-schema.sql"))
                .execute(dataSource);

        this.jdbcTemplate = new JdbcTemplate(dataSource);
        this.keyProtector = new JweKeyProtector("master-01", KeyMaterialLoader.generateKey());
    }

    @Test
    void inMemoryKeyRepositoryEnforcesGlobalKidUniquenessAndActiveStatusWithoutPrimaryCoupling() {
        byte[] k1 = KeyMaterialLoader.generateKey();
        byte[] k2 = KeyMaterialLoader.generateKey();
        byte[] k3 = KeyMaterialLoader.generateKey();
        byte[] k4 = KeyMaterialLoader.generateKey(16);

        // Same kid across DIFFERENT algorithms must fail
        assertThatThrownBy(() -> new InMemoryKeyRepository(List.of(
                new KeyEntry(DEFAULT_ALG, "shared-kid", k1, KeyStatus.ACTIVE),
                new KeyEntry(SECOND_ALGORITHM, "shared-kid", k4, KeyStatus.ACTIVE)
        ))).isInstanceOf(KeyAlreadyExistsException.class);

        InMemoryKeyRepository repo = new InMemoryKeyRepository(List.of(
                new KeyEntry(DEFAULT_ALG, "aes256-k1", k1, KeyStatus.ACTIVE),
                new KeyEntry(DEFAULT_ALG, "aes256-k2", k2, KeyStatus.ACTIVE),
                new KeyEntry(DEFAULT_ALG, "aes256-k3", k3, KeyStatus.DISABLED),
                new KeyEntry(SECOND_ALGORITHM, "aes128-k1", k4, KeyStatus.ACTIVE)
        ));

        assertThat(repo.getKey("aes256-k1").kid()).isEqualTo("aes256-k1");
        assertThat(repo.getKey("aes256-k2").status()).isEqualTo(KeyStatus.ACTIVE);
        assertThat(repo.getKey(SECOND_ALGORITHM, "aes128-k1").kid()).isEqualTo("aes128-k1");

        // Cross-algorithm confusion is rejected by getKey(expectedAlg, kid)
        assertThatThrownBy(() -> repo.getKey(DEFAULT_ALG, "aes128-k1"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(SECOND_ALGORITHM);

        assertThatThrownBy(() -> repo.getKey("aes256-k3"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("DISABLED");
    }

    @Test
    void jdbcSeparatesCryptoKeyDtoFromRuntimeKeyEntryWithoutPrimaryCoupling() {
        JdbcKeyManageService service = new JdbcKeyManageService(
                this.jdbcTemplate, this.keyProtector);

        CryptoKey a256Key = service.generateKey(DEFAULT_ALG, "a256-01");
        CryptoKey a128Key = service.generateKey(SECOND_ALGORITHM, "a128-01");

        assertThat(a256Key.getStatus()).isEqualTo(KeyStatus.ACTIVE);
        assertThat(a128Key.getStatus()).isEqualTo(KeyStatus.ACTIVE);
        assertThat(Objects.requireNonNull(service.loadKeyEntryByKid("a128-01")).material()).hasSize(16);

        // reloadKeyEntry hydrates DTO metadata cleanly
        DefaultCryptoKey reloaded = new DefaultCryptoKey();
        reloaded.reloadKeyEntry(Objects.requireNonNull(service.loadKeyEntryByKid("a256-01")));
        assertThat(reloaded).isEqualTo(new DefaultCryptoKey(DEFAULT_ALG, "a256-01", KeyStatus.ACTIVE));

        // Reusing an existing kid under a DIFFERENT algorithm is rejected
        assertThatThrownBy(() -> service.generateKey(SECOND_ALGORITHM, "a256-01"))
                .isInstanceOf(KeyAlreadyExistsException.class)
                .hasMessageContaining("a256-01");

        // updateKey(CryptoKey) applies full-overwrite semantics and rejects algorithm mutations
        DefaultCryptoKey badAlgUpdate = new DefaultCryptoKey(DEFAULT_ALG, "a128-01", KeyStatus.DISABLED);
        assertThatThrownBy(() -> service.updateKey(badAlgUpdate))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("immutable");

        DefaultCryptoKey disableOld = new DefaultCryptoKey(null, "a128-01", KeyStatus.DISABLED);
        service.updateKey(disableOld);
        assertThat(Objects.requireNonNull(service.loadKeyByKid("a128-01")).getStatus()).isEqualTo(KeyStatus.DISABLED);
    }

    @Test
    void managedKeyRepositorySeedsInsertIfAbsentAndExpiresStatusViaGuavaTtl() throws ParseException {
        byte[] seedMaterial = KeyMaterialLoader.generateKey();
        KeyEntry seedV0 = new KeyEntry(DEFAULT_ALG, "euler-00", seedMaterial, KeyStatus.ACTIVE);
        ManualTicker ticker = new ManualTicker();

        JdbcKeyManageService service1 = new JdbcKeyManageService(
                this.jdbcTemplate, this.keyProtector);
        ManagedKeyRepository firstBoot = new ManagedKeyRepository(
                service1, List.of(seedV0), Duration.ofSeconds(5), ManagedKeyRepository.DEFAULT_MAXIMUM_CACHE_SIZE, ticker);

        assertThat(firstBoot.getKey("euler-00").kid()).isEqualTo("euler-00");

        String rawColumn = this.jdbcTemplate.queryForObject(
                "SELECT wrapped_material FROM crypto_key WHERE kid = 'euler-00'", String.class);
        assertThat(rawColumn).isNotNull();
        assertThat(rawColumn).doesNotContain(Base64.getUrlEncoder().withoutPadding().encodeToString(seedMaterial));
        assertThat(JWEObject.parse(rawColumn).getHeader().getKeyID()).isEqualTo("master-01");

        // Disable euler-00; after TTL expires, getKey rejects it
        service1.patchKey(patchKeyDto("euler-00", KeyStatus.DISABLED));
        assertThat(firstBoot.getKey("euler-00").status()).isEqualTo(KeyStatus.ACTIVE);
        ticker.advance(Duration.ofSeconds(6));
        assertThatThrownBy(() -> firstBoot.getKey("euler-00"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("DISABLED");

        // Restart with original ACTIVE seed skips existing kid in DB (preserving DISABLED state!)
        JdbcKeyManageService service2 = new JdbcKeyManageService(
                this.jdbcTemplate, this.keyProtector);
        ManagedKeyRepository secondBoot = new ManagedKeyRepository(service2, List.of(seedV0));
        assertThat(Objects.requireNonNull(service2.loadKeyByKid("euler-00")).getStatus()).isEqualTo(KeyStatus.DISABLED);
        assertThatThrownBy(() -> secondBoot.getKey("euler-00"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("DISABLED");

        // Seed colliding on kid with a DIFFERENT algorithm fails fast
        KeyEntry crossAlgKidCollision = new KeyEntry(
                SECOND_ALGORITHM, "euler-00", KeyMaterialLoader.generateKey(16), KeyStatus.ACTIVE);
        assertThatThrownBy(() -> new ManagedKeyRepository(service2, List.of(crossAlgKidCollision)))
                .isInstanceOf(KeyAlreadyExistsException.class)
                .hasMessageContaining("euler-00");
    }

    @Test
    void dataEncryptionPolicyManagementWorksEndToEndAcrossNodes() throws Exception {
        ManualTicker ticker = new ManualTicker();
        Duration ttl = Duration.ofSeconds(5);

        JdbcKeyManageService keyService = new JdbcKeyManageService(
                this.jdbcTemplate,
                this.keyProtector);

        JdbcSettingStore settingStore = new JdbcSettingStore(this.jdbcTemplate);
        DefaultSettingService nodeASettingService = new DefaultSettingService(
                settingStore, new JacksonSettingSerializer(), new LocalSettingChangeNotifier(), ttl, 256L, ticker);
        DefaultSettingService nodeBSettingService = new DefaultSettingService(
                settingStore, new JacksonSettingSerializer(), new LocalSettingChangeNotifier(), ttl, 256L, ticker);

        SettingDataEncryptionManageService nodeAEncryptionService = new SettingDataEncryptionManageService(
                nodeASettingService, keyService);
        SettingDataEncryptionManageService nodeBEncryptionService = new SettingDataEncryptionManageService(
                nodeBSettingService, keyService);

        keyService.generateKey(DEFAULT_ALG, "k1");
        keyService.generateKey(DEFAULT_ALG, "k2");
        keyService.generateKey(SECOND_ALGORITHM, "k128");
        keyService.generateKey(DEFAULT_ALG, "k-disabled");
        keyService.patchKey(patchKeyDto("k-disabled", KeyStatus.DISABLED));

        ManagedKeyRepository keyRepo = new ManagedKeyRepository(
                keyService, null, ttl, ManagedKeyRepository.DEFAULT_MAXIMUM_CACHE_SIZE, ticker);
        assertThat(nodeAEncryptionService.initializePolicyIfAbsent(
                DataEncryptionSpec.enabled(DEFAULT_ALG, "k1"))).isTrue();

        // Node B acts as peer node reading cached policy via SettingDataEncryptionManageService
        DelegatingDataCipher cipher = new DelegatingDataCipher(
                nodeBEncryptionService::getCachedPolicySpec,
                Map.of(
                        PlainDataCipher.ALGORITHM, new PlainDataCipher(),
                        DEFAULT_ALG, new JweDataCipher(EncryptionMethod.A256GCM, keyRepo),
                        SECOND_ALGORITHM, new JweDataCipher(EncryptionMethod.A128GCM, keyRepo)
                ),
                keyRepo);

        // 1. Seeded policy (A256GCM, k1) encrypts with k1
        String ctK1 = cipher.encrypt("hello-k1");
        assertThat(JWEObject.parse(ctK1).getHeader().getKeyID()).isEqualTo("k1");

        // 2. Binding to unknown key, DISABLED key, or mismatched alg is rejected
        assertThatThrownBy(() -> nodeAEncryptionService.updatePolicy(new DefaultDataEncryptionPolicy(true, DEFAULT_ALG, "missing")))
                .isInstanceOf(KeyNotFoundException.class);
        assertThatThrownBy(() -> nodeAEncryptionService.updatePolicy(new DefaultDataEncryptionPolicy(true, DEFAULT_ALG, "k-disabled")))
                .isInstanceOf(IllegalKeyStateTransitionException.class);
        assertThatThrownBy(() -> nodeAEncryptionService.updatePolicy(new DefaultDataEncryptionPolicy(true, DEFAULT_ALG, "k128")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining(SECOND_ALGORITHM);

        // 4. Switch active encryption key on Node A to k128 via PATCH (alg auto-resolved from k128 -> A128GCM)
        DataEncryptionPolicy patched = nodeAEncryptionService.patchPolicy(new DefaultDataEncryptionPolicy(null, null, "k128"));
        assertThat(patched.getEnabled()).isTrue();
        assertThat(patched.getAlg()).isEqualTo(SECOND_ALGORITHM);
        assertThat(patched.getKid()).isEqualTo("k128");
        // Node A's local cache evicted in 0ms
        assertThat(nodeAEncryptionService.getCachedPolicySpec()).isEqualTo(DataEncryptionSpec.enabled(SECOND_ALGORITHM, "k128"));

        // Re-running initializePolicyIfAbsent with original seed (k1) does NOT overwrite persisted k128!
        assertThat(nodeBEncryptionService.initializePolicyIfAbsent(
                DataEncryptionSpec.enabled(DEFAULT_ALG, "k1"))).isFalse();

        // Advance Guava TTL on Node B -> cipher writes with k128 while still decrypting ctK1
        ticker.advance(Duration.ofSeconds(6));
        String ctK128 = cipher.encrypt("hello-k128");
        assertThat(JWEObject.parse(ctK128).getHeader().getEncryptionMethod()).isEqualTo(EncryptionMethod.A128GCM);
        assertThat(JWEObject.parse(ctK128).getHeader().getKeyID()).isEqualTo("k128");
        assertThat(cipher.decrypt(ctK1)).isEqualTo("hello-k1");

        // 5. Disable encryption -> new writes become PlainObject ("alg":"none"), and k128 can now be disabled/deleted
        DataEncryptionPolicy disabledPolicy = nodeAEncryptionService.updatePolicy(
                new DefaultDataEncryptionPolicy(false, null, null));
        assertThat(disabledPolicy.getEnabled()).isFalse();
        assertThat(disabledPolicy.getAlg()).isNull();
        assertThat(disabledPolicy.getKid()).isNull();

        ticker.advance(Duration.ofSeconds(6));
        String ctPlain = cipher.encrypt("plaintext-mode");
        assertThat(JOSEObject.parse(ctPlain)).isInstanceOf(PlainObject.class);
        assertThat(cipher.decrypt(ctPlain)).isEqualTo("plaintext-mode");
        assertThat(cipher.decrypt(ctK1)).isEqualTo("hello-k1");
        assertThat(cipher.decrypt(ctK128)).isEqualTo("hello-k128");

        // k128 is no longer bound to active encryption, so disabling and deleting succeeds
        keyService.patchKey(patchKeyDto("k128", KeyStatus.DISABLED));
        keyService.deleteKey("k128");
        assertThat(keyService.loadKeyByKid("k128")).isNull();
    }

    @Test
    void crossNodeUnknownKidLoadsOnDemandViaGuavaLoadingCacheWithoutWaitingForTtl() throws ParseException {
        ManualTicker tickerA = new ManualTicker();
        ManualTicker tickerB = new ManualTicker();

        JdbcKeyManageService serviceA = new JdbcKeyManageService(
                this.jdbcTemplate, this.keyProtector);
        ManagedKeyRepository repoA = new ManagedKeyRepository(
                serviceA, null, Duration.ofMinutes(10), ManagedKeyRepository.DEFAULT_MAXIMUM_CACHE_SIZE, tickerA);

        JdbcKeyManageService serviceB = new JdbcKeyManageService(
                this.jdbcTemplate, this.keyProtector);
        ManagedKeyRepository repoB = new ManagedKeyRepository(
                serviceB, null, Duration.ofMinutes(10), ManagedKeyRepository.DEFAULT_MAXIMUM_CACHE_SIZE, tickerB);

        serviceA.generateKey(DEFAULT_ALG, "initial");
        DataCipher cipherA = new JweDataCipher(repoA, "initial");
        assertThat(cipherA.decrypt(cipherA.encrypt("warmup"))).isEqualTo("warmup");

        // Node B mints a new key and encrypts with it
        serviceB.generateKey(DEFAULT_ALG, "minted-on-node-b");
        DataCipher cipherB = new JweDataCipher(repoB, "minted-on-node-b");
        String ciphertextFromNodeB = cipherB.encrypt("cross-node-payload");
        assertThat(JWEObject.parse(ciphertextFromNodeB).getHeader().getKeyID()).isEqualTo("minted-on-node-b");

        // Node A's ticker has NOT advanced (0ns out of 10min TTL), yet unknown kid loads on demand!
        assertThat(cipherA.decrypt(ciphertextFromNodeB)).isEqualTo("cross-node-payload");
    }

    @Test
    void explicitRewrapKeysMigratesActiveAndDisabledKeysAllowingOldKekRetirement() {
        byte[] masterM1 = KeyMaterialLoader.generateKey();
        byte[] masterM2 = KeyMaterialLoader.generateKey();

        JdbcKeyManageService phase1Service = new JdbcKeyManageService(
                this.jdbcTemplate, new JweKeyProtector("m1", masterM1));
        phase1Service.generateKey(DEFAULT_ALG, "dek-active");
        phase1Service.generateKey(DEFAULT_ALG, "dek-disabled");
        phase1Service.patchKey(patchKeyDto("dek-disabled", KeyStatus.DISABLED));
        byte[] originalActiveBytes = Objects.requireNonNull(phase1Service.loadKeyEntryByKid("dek-active")).material();
        byte[] originalDisabledBytes = Objects.requireNonNull(phase1Service.loadKeyEntryByKid("dek-disabled")).material();

        InMemoryKeyRepository dualMasterRepo = InMemoryKeyRepository.builder()
                .addKey(JweKeyProtector.MASTER_KEY_ALGORITHM, "m1", masterM1)
                .addKey(JweKeyProtector.MASTER_KEY_ALGORITHM, "m2", masterM2)
                .build();
        JdbcKeyManageService phase2Service = new JdbcKeyManageService(
                this.jdbcTemplate, new JweKeyProtector(dualMasterRepo, "m2"));

        assertThat(phase2Service.rewrapKeys()).isEqualTo(2);
        assertThat(phase2Service.rewrapKeys()).isZero();

        // Phase 3: m1 completely retired
        JdbcKeyManageService phase3Service = new JdbcKeyManageService(
                this.jdbcTemplate, new JweKeyProtector("m2", masterM2));
        assertThat(Objects.requireNonNull(phase3Service.loadKeyEntryByKid("dek-active")).material())
                .containsExactly(originalActiveBytes);
        assertThat(Objects.requireNonNull(phase3Service.loadKeyEntryByKid("dek-disabled")).material())
                .containsExactly(originalDisabledBytes);
    }

    private static CryptoKey patchKeyDto(String kid, @Nullable KeyStatus status) {
        DefaultCryptoKey dto = new DefaultCryptoKey();
        dto.setKid(kid);
        dto.setStatus(status);
        return dto;
    }

    private static final class ManualTicker extends Ticker {

        private final AtomicLong nanos = new AtomicLong();

        @Override
        public long read() {
            return this.nanos.get();
        }

        void advance(Duration duration) {
            this.nanos.addAndGet(duration.toNanos());
        }
    }
}

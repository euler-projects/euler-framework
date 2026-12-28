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

import com.nimbusds.jose.EncryptionMethod;
import org.eulerframework.security.jwk.IllegalKeyStateTransitionException;
import org.eulerframework.security.jwk.JwkMetadata;
import org.eulerframework.security.jwk.JwkRepository;
import org.eulerframework.security.jwk.JwkStatus;
import org.eulerframework.security.jwk.KeyNotFoundException;
import org.eulerframework.setting.SettingId;
import org.eulerframework.setting.SettingService;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.util.Assert;
import org.springframework.util.StringUtils;

import java.time.Duration;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/**
 * {@link DataEncryptionManageService} implementation backed by
 * {@code euler-setting}'s extensible {@link SettingService}.
 *
 * <p>Persists the default data-encryption policy as an atomic typed
 * {@link DataEncryptionSpec} entry under {@code (namespace, settingKey)}
 * (default {@code ("euler.security.crypto", "data-encryption")}), so replacing
 * the underlying {@code SettingStore} (JDBC {@code sys_setting}, Redis,
 * MongoDB, Consul, etc.) automatically switches data-encryption policy storage
 * with zero crypto-specific persistence code:
 * <ul>
 *   <li><b>Runtime hot path ({@link #getCachedPolicySpec()})</b>: reads through
 *       {@link SettingService#getOrDefault} (backed by {@code SettingService}'s
 *       Guava cache of deserialized {@link DataEncryptionSpec} instances, with
 *       instant local-node eviction on write and {@code SettingChangeNotifier}
 *       / TTL convergence across peer nodes).</li>
 *   <li><b>Management operations ({@link #loadPolicy()},
 *       {@link #loadPolicySpec()})</b>: reads uncached via
 *       {@link SettingService#getDirectOrDefault} so multi-node administrative
 *       reads and mutations always observe live storage truth immediately.</li>
 * </ul>
 */
public class SettingDataEncryptionManageService implements DataEncryptionManageService {

    public static final String DEFAULT_NAMESPACE = "euler.security.crypto";
    public static final String DEFAULT_SETTING_KEY = "data-encryption";

    private static final int MAX_ALG_LENGTH = 64;
    private static final int MAX_KID_LENGTH = 128;
    private static final Logger log = LoggerFactory.getLogger(SettingDataEncryptionManageService.class);

    private final SettingService settingService;
    private final JwkRepository jwkRepository;
    private final String namespace;
    private final String settingKey;
    private final Set<String> supportedAlgorithms;
    private final List<String> orderedSupportedAlgorithms;

    public SettingDataEncryptionManageService(SettingService settingService,
                                              JwkRepository jwkRepository) {
        this(settingService, jwkRepository, DEFAULT_NAMESPACE, DEFAULT_SETTING_KEY, defaultSupportedAlgorithms());
    }

    public SettingDataEncryptionManageService(SettingService settingService,
                                              JwkRepository jwkRepository,
                                              String namespace,
                                              String settingKey,
                                              Collection<String> supportedAlgorithms) {
        this.settingService = Objects.requireNonNull(settingService, "settingService must not be null");
        this.jwkRepository = Objects.requireNonNull(jwkRepository, "jwkRepository must not be null");
        this.namespace = SettingId.validateNamespace(namespace);
        this.settingKey = SettingId.validateKey(settingKey);
        Assert.notEmpty(supportedAlgorithms, "supportedAlgorithms must not be empty");
        Set<String> normalizedAlgs = new LinkedHashSet<>();
        for (String alg : supportedAlgorithms) {
            Assert.hasText(alg, "supported algorithm must not be blank");
            normalizedAlgs.add(alg.toUpperCase(Locale.ROOT));
        }
        this.supportedAlgorithms = Set.copyOf(normalizedAlgs);
        this.orderedSupportedAlgorithms = List.copyOf(normalizedAlgs);
    }

    @Override
    public DataEncryptionPolicySource toPolicySource(DataEncryptionSpec initialSpec, Duration cacheTtl) {
        Objects.requireNonNull(initialSpec, "initialSpec must not be null");
        if (initialSpec.enabled()) {
            initializePolicyIfAbsent(initialSpec);
        }
        return this::getCachedPolicySpec;
    }

    /**
     * Reads the active {@link DataEncryptionSpec} through
     * {@link SettingService}'s cache (defaulting to
     * {@link DataEncryptionSpec#DISABLED}), suitable for bridging onto
     * {@code DataEncryptionPolicySource} without double caching.
     */
    public DataEncryptionSpec getCachedPolicySpec() {
        return this.settingService.getOrDefault(
                this.namespace, this.settingKey, DataEncryptionSpec.class, DataEncryptionSpec.DISABLED);
    }

    @Override
    public boolean initializePolicyIfAbsent(DataEncryptionSpec initialSpec) {
        Objects.requireNonNull(initialSpec, "initialSpec must not be null");
        DataEncryptionSpec validated = validateAndResolveSpec(
                initialSpec.enabled(), initialSpec.alg(), initialSpec.kid());
        boolean seeded = this.settingService.putIfAbsent(this.namespace, this.settingKey, validated);
        if (seeded) {
            log.info("Seeded initial data-encryption policy into settings ({}/{}): enabled={}, alg={}, kid={}",
                    this.namespace, this.settingKey, validated.enabled(), validated.alg(), validated.kid());
        }
        return seeded;
    }

    @Override
    public DataEncryptionPolicy loadPolicy() {
        return DefaultDataEncryptionPolicy.fromSpec(loadPolicySpec());
    }

    @Override
    public DataEncryptionSpec loadPolicySpec() {
        return this.settingService.getDirectOrDefault(
                this.namespace, this.settingKey, DataEncryptionSpec.class, DataEncryptionSpec.DISABLED);
    }

    @Override
    public DataEncryptionPolicy updatePolicy(DataEncryptionPolicy policy) {
        Objects.requireNonNull(policy, "policy must not be null");
        Boolean enabled = policy.getEnabled();
        Assert.notNull(enabled, "enabled must not be null");

        DataEncryptionSpec resolved = validateAndResolveSpec(enabled, policy.getAlg(), policy.getKid());
        DataEncryptionSpec persisted = this.settingService.put(this.namespace, this.settingKey, resolved);
        log.info("Updated data-encryption policy in settings ({}/{}): enabled={}, alg={}, kid={}",
                this.namespace, this.settingKey, persisted.enabled(), persisted.alg(), persisted.kid());
        return DefaultDataEncryptionPolicy.fromSpec(persisted);
    }

    @Override
    public DataEncryptionPolicy patchPolicy(DataEncryptionPolicy policy) {
        Objects.requireNonNull(policy, "policy must not be null");
        DataEncryptionSpec current = loadPolicySpec();

        boolean effectiveEnabled = policy.getEnabled() != null
                ? policy.getEnabled()
                : current.enabled();
        String effectiveKid = policy.getKid() != null
                ? policy.getKid()
                : current.kid();
        String effectiveAlg;
        if (policy.getAlg() != null) {
            effectiveAlg = policy.getAlg();
        }
        else if (policy.getKid() != null && !Objects.equals(policy.getKid(), current.kid())) {
            effectiveAlg = null;
        }
        else {
            effectiveAlg = current.alg();
        }

        DataEncryptionSpec resolved = validateAndResolveSpec(effectiveEnabled, effectiveAlg, effectiveKid);
        DataEncryptionSpec persisted = this.settingService.put(this.namespace, this.settingKey, resolved);
        log.info("Patched data-encryption policy in settings ({}/{}): enabled={}, alg={}, kid={}",
                this.namespace, this.settingKey, persisted.enabled(), persisted.alg(), persisted.kid());
        return DefaultDataEncryptionPolicy.fromSpec(persisted);
    }

    @Override
    public List<String> supportedAlgorithms() {
        return this.orderedSupportedAlgorithms;
    }

    @Override
    public List<JwkMetadata> listAvailableKeys(@Nullable String alg) {
        String filterAlg = null;
        if (StringUtils.hasText(alg)) {
            filterAlg = validateAndNormalizeAlg(alg);
            if (!this.supportedAlgorithms.contains(filterAlg)) {
                return List.of();
            }
        }
        return this.jwkRepository.loadMetadata(filterAlg).stream()
                .filter(this::isEligibleEncryptionKey)
                .toList();
    }

    private boolean isEligibleEncryptionKey(JwkMetadata key) {
        if (key.getStatus() != JwkStatus.ACTIVE) {
            return false;
        }
        if (Boolean.FALSE.equals(key.getHasPrivate())) {
            return false;
        }
        String keyAlg = key.getAlg();
        return StringUtils.hasText(key.getKid())
                && StringUtils.hasText(keyAlg)
                && this.supportedAlgorithms.contains(keyAlg.toUpperCase(Locale.ROOT));
    }

    private DataEncryptionSpec validateAndResolveSpec(boolean enabled,
                                                      @Nullable String requestedAlg,
                                                      @Nullable String requestedKid) {
        if (!enabled) {
            return DataEncryptionSpec.DISABLED;
        }
        if (!StringUtils.hasText(requestedKid)) {
            throw new IllegalArgumentException("kid is required when data encryption is enabled");
        }
        String validKid = validateKid(requestedKid);
        JwkMetadata key = this.jwkRepository.getMetadata(validKid);
        if (key == null) {
            throw new KeyNotFoundException(validKid);
        }
        if (key.getStatus() != JwkStatus.ACTIVE) {
            throw new IllegalKeyStateTransitionException("Key '" + validKid
                    + "' has status " + key.getStatus()
                    + " and cannot be bound to active data encryption; choose an ACTIVE key");
        }
        if (Boolean.FALSE.equals(key.getHasPrivate())) {
            throw new IllegalArgumentException("Key '" + validKid
                    + "' does not contain secret key material and cannot be bound to data encryption");
        }
        String keyAlg = validateAndNormalizeAlg(
                Objects.requireNonNull(key.getAlg(), "Persisted key has null alg"));
        if (!this.supportedAlgorithms.contains(keyAlg)) {
            throw new IllegalArgumentException("Key '" + validKid + "' uses algorithm '" + keyAlg
                    + "', which is not a supported data-encryption algorithm; supported: "
                    + this.orderedSupportedAlgorithms);
        }
        if (StringUtils.hasText(requestedAlg)) {
            String normalizedRequestedAlg = validateAndNormalizeAlg(requestedAlg);
            if (!this.supportedAlgorithms.contains(normalizedRequestedAlg)) {
                throw new IllegalArgumentException("Unsupported data-encryption algorithm '" + requestedAlg
                        + "'; supported: " + this.orderedSupportedAlgorithms);
            }
            if (!keyAlg.equals(normalizedRequestedAlg)) {
                throw new IllegalArgumentException("Key '" + validKid + "' belongs to algorithm '"
                        + keyAlg + "', expected '" + normalizedRequestedAlg + "'");
            }
        }
        return DataEncryptionSpec.enabled(keyAlg, validKid);
    }

    private static String validateAndNormalizeAlg(String alg) {
        Assert.hasText(alg, "alg must not be blank");
        if (alg.length() > MAX_ALG_LENGTH) {
            throw new IllegalArgumentException("alg exceeds maximum length of " + MAX_ALG_LENGTH + " characters");
        }
        for (int i = 0; i < alg.length(); i++) {
            char c = alg.charAt(i);
            if (c <= 0x1F || c == 0x7F || Character.isWhitespace(c)) {
                throw new IllegalArgumentException("alg must not contain whitespace or control characters");
            }
        }
        return alg.toUpperCase(Locale.ROOT);
    }

    private static String validateKid(@Nullable String kid) {
        Assert.hasText(kid, "kid must not be blank");
        String nonNullKid = Objects.requireNonNull(kid);
        if (nonNullKid.length() > MAX_KID_LENGTH) {
            throw new IllegalArgumentException("kid exceeds maximum length of " + MAX_KID_LENGTH + " characters");
        }
        for (int i = 0; i < nonNullKid.length(); i++) {
            char c = nonNullKid.charAt(i);
            if (c <= 0x1F || c == 0x7F || c == '/' || Character.isWhitespace(c)) {
                throw new IllegalArgumentException("kid must not contain whitespace, '/' or control characters");
            }
        }
        return nonNullKid;
    }

    private static List<String> defaultSupportedAlgorithms() {
        return JweDataCipher.SUPPORTED_ENCRYPTION_METHODS.stream()
                .map(EncryptionMethod::getName)
                .toList();
    }
}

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
package org.eulerframework.security.crypto.policy;

import com.google.common.base.Ticker;
import com.google.common.cache.CacheBuilder;
import com.google.common.cache.CacheLoader;
import com.google.common.cache.LoadingCache;
import com.google.common.util.concurrent.UncheckedExecutionException;
import com.nimbusds.jose.util.JSONObjectUtils;
import org.eulerframework.setting.SettingEntry;
import org.eulerframework.setting.SettingId;
import org.eulerframework.setting.SettingStore;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.text.ParseException;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Persistent {@link DataEncryptionPolicySource} backed directly by
 * {@code euler-setting}'s pluggable {@link SettingStore} SPI (without
 * requiring {@code SettingService}).
 *
 * <p>Stores the {@link DataEncryptionPolicy} as an atomic JSON payload under
 * {@code (namespace, settingKey)} (default
 * {@code ("euler.security.crypto", "data-encryption")}):
 * <ul>
 *   <li><b>Runtime hot path ({@link #getPolicy()})</b>: reads through a
 *       single-entry Guava {@link LoadingCache} with {@code expireAfterWrite}
 *       TTL semantics (default {@link #DEFAULT_CACHE_TTL}) so per-field
 *       encryption never hammers the backing store.</li>
 *   <li><b>Administrative reads ({@link #loadPolicy()})</b>: reads directly
 *       from {@link SettingStore}, bypassing the local TTL cache.</li>
 *   <li><b>Writes ({@link #savePolicy(DataEncryptionPolicy)},
 *       {@link #initializeIfAbsent(DataEncryptionPolicy)})</b>: persists
 *       atomically to {@link SettingStore} and invalidates the local cache
 *       immediately; peer nodes converge within {@code cacheTtl}.</li>
 * </ul>
 */
public class SettingStoreDataEncryptionPolicySource implements DataEncryptionPolicySource {

    public static final String DEFAULT_NAMESPACE = "euler.security.crypto";
    public static final String DEFAULT_SETTING_KEY = "data-encryption";
    public static final Duration DEFAULT_CACHE_TTL = Duration.ofSeconds(5);

    private static final String SINGLETON_CACHE_KEY = "default";
    private static final Logger log = LoggerFactory.getLogger(SettingStoreDataEncryptionPolicySource.class);

    private final SettingStore settingStore;
    private final String namespace;
    private final String settingKey;
    private final LoadingCache<String, DataEncryptionPolicy> policyCache;

    public SettingStoreDataEncryptionPolicySource(SettingStore settingStore) {
        this(settingStore, DEFAULT_NAMESPACE, DEFAULT_SETTING_KEY, DEFAULT_CACHE_TTL, Ticker.systemTicker());
    }

    public SettingStoreDataEncryptionPolicySource(SettingStore settingStore, Duration cacheTtl) {
        this(settingStore, DEFAULT_NAMESPACE, DEFAULT_SETTING_KEY, cacheTtl, Ticker.systemTicker());
    }

    public SettingStoreDataEncryptionPolicySource(SettingStore settingStore,
                                                  String namespace,
                                                  String settingKey,
                                                  Duration cacheTtl,
                                                  Ticker ticker) {
        this.settingStore = Objects.requireNonNull(settingStore, "settingStore must not be null");
        this.namespace = SettingId.validateNamespace(namespace);
        this.settingKey = SettingId.validateKey(settingKey);
        Objects.requireNonNull(cacheTtl, "cacheTtl must not be null");
        Objects.requireNonNull(ticker, "ticker must not be null");
        if (cacheTtl.isNegative()) {
            throw new IllegalArgumentException("cacheTtl must not be negative");
        }

        this.policyCache = CacheBuilder.newBuilder()
                .expireAfterWrite(cacheTtl)
                .maximumSize(1L)
                .ticker(ticker)
                .build(new CacheLoader<>() {
                    @Override
                    public DataEncryptionPolicy load(String key) {
                        return loadPolicy();
                    }
                });
    }

    @Override
    public DataEncryptionPolicy getPolicy() {
        try {
            return this.policyCache.getUnchecked(SINGLETON_CACHE_KEY);
        }
        catch (UncheckedExecutionException ex) {
            Throwable cause = ex.getCause();
            if (cause instanceof RuntimeException runtimeException) {
                throw runtimeException;
            }
            throw new IllegalStateException(ex.getMessage(), cause);
        }
    }

    @Override
    public DataEncryptionPolicy loadPolicy() {
        SettingEntry entry = this.settingStore.find(this.namespace, this.settingKey);
        if (entry == null) {
            return DataEncryptionPolicy.DISABLED;
        }
        return deserialize(entry.value());
    }

    @Override
    public DataEncryptionPolicy savePolicy(DataEncryptionPolicy policy) {
        Objects.requireNonNull(policy, "policy must not be null");
        SettingEntry persisted = this.settingStore.put(this.namespace, this.settingKey, serialize(policy));
        this.policyCache.invalidateAll();
        DataEncryptionPolicy resolved = deserialize(persisted.value());
        log.info("Saved data-encryption policy in SettingStore ({}/{}): enabled={}, alg={}, kid={}",
                this.namespace, this.settingKey, resolved.enabled(), resolved.alg(), resolved.kid());
        return resolved;
    }

    @Override
    public boolean initializeIfAbsent(DataEncryptionPolicy initialPolicy) {
        Objects.requireNonNull(initialPolicy, "initialPolicy must not be null");
        boolean inserted = this.settingStore.putIfAbsent(this.namespace, this.settingKey, serialize(initialPolicy));
        if (inserted) {
            this.policyCache.invalidateAll();
            log.info("Seeded initial data-encryption policy in SettingStore ({}/{}): enabled={}, alg={}, kid={}",
                    this.namespace, this.settingKey, initialPolicy.enabled(), initialPolicy.alg(), initialPolicy.kid());
        }
        return inserted;
    }

    private static String serialize(DataEncryptionPolicy policy) {
        Map<String, @Nullable Object> json = new LinkedHashMap<>();
        json.put("enabled", policy.enabled());
        json.put("alg", policy.alg());
        json.put("kid", policy.kid());
        return JSONObjectUtils.toJSONString(json);
    }

    private static DataEncryptionPolicy deserialize(String raw) {
        try {
            Map<String, Object> json = JSONObjectUtils.parse(raw);
            boolean enabled = JSONObjectUtils.getBoolean(json, "enabled");
            if (!enabled) {
                return DataEncryptionPolicy.DISABLED;
            }
            String alg = JSONObjectUtils.getString(json, "alg");
            String kid = JSONObjectUtils.getString(json, "kid");
            return DataEncryptionPolicy.enabled(alg, kid);
        }
        catch (ParseException | IllegalArgumentException ex) {
            throw new IllegalStateException("Failed to deserialize DataEncryptionPolicy from setting value", ex);
        }
    }
}

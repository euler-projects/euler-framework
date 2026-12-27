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
package org.eulerframework.security.kms;

import com.google.common.base.Ticker;
import com.google.common.cache.CacheBuilder;
import com.google.common.cache.CacheLoader;
import com.google.common.cache.LoadingCache;
import com.google.common.util.concurrent.UncheckedExecutionException;
import org.eulerframework.security.crypto.DataEncryptionPolicySource;
import org.eulerframework.security.crypto.DataEncryptionSpec;
import org.eulerframework.security.jwk.ManagedJwkRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.util.Objects;

/**
 * {@link DataEncryptionPolicySource} bridge that adapts a persistent
 * {@link DataEncryptionManageService} onto the runtime lookup contract consumed
 * by {@link org.eulerframework.security.crypto.DelegatingDataCipher}, backed by
 * a Guava {@link LoadingCache} with {@code expireAfterWrite} TTL semantics and
 * {@code insert-if-absent} bootstrap seeding.
 */
public class ManagedDataEncryptionPolicySource implements DataEncryptionPolicySource {

    public static final Duration DEFAULT_CACHE_TTL = ManagedJwkRepository.DEFAULT_CACHE_TTL;

    private static final String SINGLETON_CACHE_KEY = "default";
    private static final Logger log = LoggerFactory.getLogger(ManagedDataEncryptionPolicySource.class);

    private final LoadingCache<String, DataEncryptionSpec> policyCache;

    public ManagedDataEncryptionPolicySource(DataEncryptionManageService manageService) {
        this(manageService, DataEncryptionSpec.DISABLED, DEFAULT_CACHE_TTL, Ticker.systemTicker());
    }

    public ManagedDataEncryptionPolicySource(DataEncryptionManageService manageService,
                                             DataEncryptionSpec initialSpec,
                                             Duration cacheTtl) {
        this(manageService, initialSpec, cacheTtl, Ticker.systemTicker());
    }

    public ManagedDataEncryptionPolicySource(DataEncryptionManageService manageService,
                                             DataEncryptionSpec initialSpec,
                                             Duration cacheTtl,
                                             Ticker ticker) {
        Objects.requireNonNull(manageService, "manageService must not be null");
        Objects.requireNonNull(initialSpec, "initialSpec must not be null");
        Objects.requireNonNull(cacheTtl, "cacheTtl must not be null");
        Objects.requireNonNull(ticker, "ticker must not be null");
        if (cacheTtl.isNegative()) {
            throw new IllegalArgumentException("cacheTtl must not be negative");
        }

        if (initialSpec.enabled()) {
            boolean seeded = manageService.initializePolicyIfAbsent(initialSpec);
            if (seeded) {
                log.info("Seeded initial data-encryption policy: enabled={}, alg={}, kid={}",
                        initialSpec.enabled(), initialSpec.alg(), initialSpec.kid());
            }
            else {
                log.debug("Persisted data-encryption policy already present in store, skipping seed");
            }
        }

        this.policyCache = CacheBuilder.newBuilder()
                .expireAfterWrite(cacheTtl)
                .maximumSize(1L)
                .ticker(ticker)
                .build(new CacheLoader<>() {
                    @Override
                    public DataEncryptionSpec load(String key) {
                        return manageService.loadPolicySpec();
                    }
                });
    }

    @Override
    public DataEncryptionSpec getPolicy() {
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
}

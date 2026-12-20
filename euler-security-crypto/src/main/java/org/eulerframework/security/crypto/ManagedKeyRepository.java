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
import com.google.common.cache.CacheBuilder;
import com.google.common.cache.CacheLoader;
import com.google.common.cache.LoadingCache;
import com.google.common.util.concurrent.UncheckedExecutionException;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.util.Assert;
import org.springframework.util.CollectionUtils;

import java.time.Duration;
import java.util.Collection;
import java.util.Locale;
import java.util.Objects;

/**
 * {@link KeyRepository} bridge that adapts a lifecycle-aware
 * {@link KeyManageService} onto the runtime lookup contract consumed by
 * cryptographic components, backed by a Guava {@link LoadingCache} with
 * {@code expireAfterWrite} TTL semantics.
 *
 * <h2>Caching behavior</h2>
 * <ul>
 *   <li>Keys are cached by globally unique {@code kid} ({@code kid -> KeyEntry}),
 *       delegating to {@link KeyManageService#loadKeyEntryByKid(String)}.</li>
 *   <li>A brand-new {@code kid} minted on a peer node is naturally a cache miss
 *       and loads on demand without manual reload hooks.</li>
 *   <li>{@link KeyStatus#DISABLED} transitions converge automatically across
 *       all nodes once {@code cacheTtl} elapses.</li>
 * </ul>
 *
 * <h2>Bootstrap seeding ({@code insert-if-absent})</h2>
 * Initial {@link KeyEntry} seeds supplied at construction time are inserted
 * only when their {@code kid} is absent from the underlying
 * {@link KeyManageService}. Existing persisted keys with the same {@code alg}
 * and {@code kid} are skipped on restart so runtime mutations are preserved;
 * cross-algorithm {@code kid} collisions fail fast with
 * {@link KeyAlreadyExistsException}.
 */
public class ManagedKeyRepository implements KeyRepository {

    public static final Duration DEFAULT_CACHE_TTL = Duration.ofSeconds(5);
    public static final long DEFAULT_MAXIMUM_CACHE_SIZE = 1024L;

    private static final Logger log = LoggerFactory.getLogger(ManagedKeyRepository.class);

    private final KeyManageService manageService;
    private final LoadingCache<String, KeyEntry> keyByKidCache;

    public ManagedKeyRepository(KeyManageService manageService) {
        this(manageService, null, DEFAULT_CACHE_TTL, DEFAULT_MAXIMUM_CACHE_SIZE, Ticker.systemTicker());
    }

    public ManagedKeyRepository(KeyManageService manageService,
                                @Nullable Collection<KeyEntry> initialEntries) {
        this(manageService, initialEntries, DEFAULT_CACHE_TTL, DEFAULT_MAXIMUM_CACHE_SIZE, Ticker.systemTicker());
    }

    public ManagedKeyRepository(KeyManageService manageService,
                                @Nullable Collection<KeyEntry> initialEntries,
                                Duration cacheTtl) {
        this(manageService, initialEntries, cacheTtl, DEFAULT_MAXIMUM_CACHE_SIZE, Ticker.systemTicker());
    }

    public ManagedKeyRepository(KeyManageService manageService,
                                @Nullable Collection<KeyEntry> initialEntries,
                                Duration cacheTtl,
                                long maximumCacheSize,
                                Ticker ticker) {
        this.manageService = Objects.requireNonNull(manageService, "manageService must not be null");
        Objects.requireNonNull(cacheTtl, "cacheTtl must not be null");
        Objects.requireNonNull(ticker, "ticker must not be null");
        if (cacheTtl.isNegative()) {
            throw new IllegalArgumentException("cacheTtl must not be negative");
        }
        if (maximumCacheSize <= 0L) {
            throw new IllegalArgumentException("maximumCacheSize must be positive");
        }

        if (!CollectionUtils.isEmpty(initialEntries)) {
            seedInitialEntries(initialEntries);
        }

        this.keyByKidCache = CacheBuilder.newBuilder()
                .expireAfterWrite(cacheTtl)
                .maximumSize(maximumCacheSize)
                .ticker(ticker)
                .build(new CacheLoader<>() {
                    @Override
                    public KeyEntry load(String kid) {
                        KeyEntry entry = manageService.loadKeyEntryByKid(kid);
                        if (entry == null) {
                            throw new IllegalStateException("No key registered with kid '" + kid + "'");
                        }
                        return canonicalizeAlg(entry, normalize(entry.alg()));
                    }
                });
    }

    @Override
    public KeyEntry getKey(String kid) {
        Assert.hasText(kid, "kid must not be blank");
        KeyEntry entry = getUnchecked(this.keyByKidCache, kid);
        if (entry.status() != KeyStatus.ACTIVE) {
            throw new IllegalStateException("Key '" + kid + "' (algorithm '"
                    + entry.alg() + "') is " + entry.status());
        }
        return entry;
    }

    private void seedInitialEntries(Collection<KeyEntry> initialEntries) {
        for (KeyEntry seed : initialEntries) {
            Objects.requireNonNull(seed, "seed entry must not be null");
            String canonicalAlg = normalize(seed.alg());
            CryptoKey existing = this.manageService.loadKeyByKid(seed.kid());
            if (existing != null) {
                String existingAlg = Objects.requireNonNullElse(existing.getAlg(), "");
                if (!existingAlg.equalsIgnoreCase(canonicalAlg)) {
                    throw new KeyAlreadyExistsException(seed.kid(), existingAlg);
                }
                log.debug("Seed crypto key already present in store, skipping: alg={}, kid={}",
                        canonicalAlg, seed.kid());
                continue;
            }

            KeyEntry toInsert = canonicalizeAlg(seed, canonicalAlg);
            try {
                CryptoKey created = this.manageService.createKey(toInsert);
                log.info("Seeded crypto key into ManagedKeyRepository: alg={}, kid={}, status={}",
                        created.getAlg(), created.getKid(), created.getStatus());
            }
            catch (KeyAlreadyExistsException ex) {
                CryptoKey concurrent = this.manageService.loadKeyByKid(seed.kid());
                if (concurrent != null && !canonicalAlg.equalsIgnoreCase(concurrent.getAlg())) {
                    throw ex;
                }
                log.debug("Seed crypto key inserted concurrently by peer instance, skipping: alg={}, kid={}",
                        canonicalAlg, seed.kid());
            }
        }
    }

    private static <K, V> V getUnchecked(LoadingCache<K, V> cache, K key) {
        try {
            return cache.getUnchecked(key);
        }
        catch (UncheckedExecutionException ex) {
            Throwable cause = ex.getCause();
            if (cause instanceof RuntimeException runtimeException) {
                throw runtimeException;
            }
            throw new IllegalStateException(ex.getMessage(), cause);
        }
    }

    private static KeyEntry canonicalizeAlg(KeyEntry entry, String canonicalAlg) {
        return entry.alg().equals(canonicalAlg)
                ? entry
                : new KeyEntry(canonicalAlg, entry.kid(), entry.material(), entry.status());
    }

    private static String normalize(String alg) {
        return alg.toUpperCase(Locale.ROOT);
    }
}

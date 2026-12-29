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

import com.google.common.base.Ticker;
import com.google.common.cache.CacheBuilder;
import com.google.common.cache.CacheLoader;
import com.google.common.cache.LoadingCache;
import com.google.common.util.concurrent.UncheckedExecutionException;
import com.nimbusds.jose.jwk.JWK;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.util.Assert;
import org.springframework.util.CollectionUtils;

import java.time.Duration;
import java.util.Collection;
import java.util.Date;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * {@link JwkRepository} adapter that bridges a lifecycle-aware
 * {@link JwkManageService} onto the runtime lookup contract consumed by
 * cryptographic components ({@code JweDataEncryptor}, {@code RepositoryJwkSource}).
 *
 * <h2>Caching behavior</h2>
 * <ul>
 *   <li>Private/full point lookups ({@link #getJwk(String)}) are cached by
 *       globally unique {@code kid} in a Guava {@link LoadingCache} with
 *       {@code expireAfterWrite} TTL semantics, delegating to
 *       {@link JwkManageService#loadJwkEntryByKid(String)}.</li>
 *   <li>Public-only point lookups ({@link #getPublicJwk(String)}) use a
 *       separate Guava {@link LoadingCache} backed by
 *       {@link JwkManageService#loadPublicJwkByKid(String)} so private keys are
 *       never read or decrypted when only public keys are requested.</li>
 *   <li>Set projections ({@link #loadPublicJwks()},
 *       {@link #loadByStatus(JwkStatus)}, {@link #loadAll()}) and fingerprint
 *       probes ({@link #fingerprint()}) pass straight through to
 *       {@link JwkManageService}, letting {@code RepositoryJwkSource} manage its
 *       own fingerprint-gated snapshot cache.</li>
 * </ul>
 */
public class ManagedJwkRepository implements JwkRepository {

    public static final Duration DEFAULT_CACHE_TTL = Duration.ofSeconds(5);
    public static final long DEFAULT_MAXIMUM_CACHE_SIZE = 1024L;

    /**
     * Strategy applied when seeding {@code initialEntries} into the backing
     * {@link JwkManageService} during repository construction.
     */
    public enum SeedMode {
        /** Insert only when {@code kid} is absent; preserve existing persisted state. */
        INSERT_IF_ABSENT,
        /** Insert absent entries and overwrite existing entries sharing the same {@code kid}. */
        UPSERT
    }

    private static final Logger log = LoggerFactory.getLogger(ManagedJwkRepository.class);

    private final JwkManageService manageService;
    private final LoadingCache<String, JwkEntry> jwkByKidCache;
    private final LoadingCache<String, Optional<JWK>> publicJwkByKidCache;

    public ManagedJwkRepository(JwkManageService manageService) {
        this(manageService, null, SeedMode.INSERT_IF_ABSENT,
                DEFAULT_CACHE_TTL, DEFAULT_MAXIMUM_CACHE_SIZE, Ticker.systemTicker());
    }

    public ManagedJwkRepository(JwkManageService manageService,
                                @Nullable Collection<JwkEntry> initialEntries) {
        this(manageService, initialEntries, SeedMode.INSERT_IF_ABSENT,
                DEFAULT_CACHE_TTL, DEFAULT_MAXIMUM_CACHE_SIZE, Ticker.systemTicker());
    }

    public ManagedJwkRepository(JwkManageService manageService,
                                @Nullable Collection<JwkEntry> initialEntries,
                                SeedMode seedMode) {
        this(manageService, initialEntries, seedMode,
                DEFAULT_CACHE_TTL, DEFAULT_MAXIMUM_CACHE_SIZE, Ticker.systemTicker());
    }

    public ManagedJwkRepository(JwkManageService manageService,
                                @Nullable Collection<JwkEntry> initialEntries,
                                Duration cacheTtl) {
        this(manageService, initialEntries, SeedMode.INSERT_IF_ABSENT,
                cacheTtl, DEFAULT_MAXIMUM_CACHE_SIZE, Ticker.systemTicker());
    }

    public ManagedJwkRepository(JwkManageService manageService,
                                @Nullable Collection<JwkEntry> initialEntries,
                                SeedMode seedMode,
                                Duration cacheTtl) {
        this(manageService, initialEntries, seedMode,
                cacheTtl, DEFAULT_MAXIMUM_CACHE_SIZE, Ticker.systemTicker());
    }

    public ManagedJwkRepository(JwkManageService manageService,
                                @Nullable Collection<JwkEntry> initialEntries,
                                SeedMode seedMode,
                                Duration cacheTtl,
                                long maximumCacheSize,
                                Ticker ticker) {
        this.manageService = Objects.requireNonNull(manageService, "manageService must not be null");
        Objects.requireNonNull(seedMode, "seedMode must not be null");
        Objects.requireNonNull(cacheTtl, "cacheTtl must not be null");
        Objects.requireNonNull(ticker, "ticker must not be null");
        if (cacheTtl.isNegative()) {
            throw new IllegalArgumentException("cacheTtl must not be negative");
        }
        if (maximumCacheSize <= 0L) {
            throw new IllegalArgumentException("maximumCacheSize must be positive");
        }

        if (!CollectionUtils.isEmpty(initialEntries)) {
            seedInitialEntries(initialEntries, seedMode);
        }

        this.jwkByKidCache = CacheBuilder.newBuilder()
                .expireAfterWrite(cacheTtl)
                .maximumSize(maximumCacheSize)
                .ticker(ticker)
                .build(new CacheLoader<>() {
                    @Override
                    public JwkEntry load(String kid) {
                        JwkEntry entry = manageService.loadJwkEntryByKid(kid);
                        if (entry == null) {
                            throw new IllegalStateException("No key registered with kid '" + kid + "'");
                        }
                        return entry;
                    }
                });

        this.publicJwkByKidCache = CacheBuilder.newBuilder()
                .expireAfterWrite(cacheTtl)
                .maximumSize(maximumCacheSize)
                .ticker(ticker)
                .build(new CacheLoader<>() {
                    @Override
                    public Optional<JWK> load(String kid) {
                        return Optional.ofNullable(manageService.loadPublicJwkByKid(kid));
                    }
                });
    }

    @Override
    public JwkEntry getJwk(String kid) {
        Assert.hasText(kid, "kid must not be blank");
        JwkEntry entry = getUnchecked(this.jwkByKidCache, kid);
        if (!entry.canDecrypt()) {
            throw new IllegalStateException("Key '" + kid + "' (algorithm '"
                    + entry.alg() + "') is " + entry.status());
        }
        return entry;
    }

    @Override
    public @Nullable JWK getPublicJwk(String kid) {
        Assert.hasText(kid, "kid must not be blank");
        JWK publicJwk = getUnchecked(this.publicJwkByKidCache, kid).orElse(null);
        if (publicJwk == null) {
            return null;
        }
        if (publicJwk.getExpirationTime() != null && publicJwk.getExpirationTime().before(new Date())) {
            return null;
        }
        return publicJwk;
    }

    @Override
    public List<JWK> loadPublicJwks() {
        return this.manageService.listPublicJwks();
    }

    @Override
    public @Nullable JwkMetadata getMetadata(String kid) {
        Assert.hasText(kid, "kid must not be blank");
        return this.manageService.loadJwkByKid(kid);
    }

    @Override
    public List<JwkMetadata> loadMetadata(@Nullable String alg) {
        return this.manageService.listJwks(alg);
    }

    @Override
    public List<JwkEntry> loadByStatus(JwkStatus status) {
        Assert.notNull(status, "status must not be null");
        return this.manageService.listJwkEntriesByStatus(status);
    }

    @Override
    public List<JwkEntry> loadAll() {
        return this.manageService.listJwkEntries();
    }

    @Override
    public String fingerprint() {
        return this.manageService.getFingerprint();
    }

    private void seedInitialEntries(Collection<JwkEntry> initialEntries, SeedMode seedMode) {
        for (JwkEntry seed : initialEntries) {
            Objects.requireNonNull(seed, "seed entry must not be null");
            JwkMetadata existing = this.manageService.loadJwkByKid(seed.kid());
            if (seedMode == SeedMode.UPSERT) {
                if (existing == null) {
                    try {
                        this.manageService.createJwk(seed);
                    }
                    catch (KeyAlreadyExistsException ex) {
                        this.manageService.updateJwk(seed);
                    }
                }
                else {
                    this.manageService.updateJwk(seed);
                }
                continue;
            }

            // SeedMode.INSERT_IF_ABSENT
            if (existing != null) {
                String existingAlg = Objects.requireNonNullElse(existing.getAlg(), "");
                if (!existingAlg.equalsIgnoreCase(seed.alg())) {
                    throw new KeyAlreadyExistsException(seed.kid(), existingAlg);
                }
                log.debug("Seed JWK already present in store, skipping: alg={}, kid={}",
                        seed.alg(), seed.kid());
                continue;
            }

            try {
                JwkMetadata created = this.manageService.createJwk(seed);
                log.info("Seeded JWK into ManagedJwkRepository: kty={}, alg={}, kid={}, status={}",
                        created.getKty(), created.getAlg(), created.getKid(), created.getStatus());
            }
            catch (KeyAlreadyExistsException ex) {
                JwkMetadata concurrent = this.manageService.loadJwkByKid(seed.kid());
                if (concurrent != null && !seed.alg().equalsIgnoreCase(concurrent.getAlg())) {
                    throw ex;
                }
                log.debug("Seed JWK inserted concurrently by peer instance, skipping: alg={}, kid={}",
                        seed.alg(), seed.kid());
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
}

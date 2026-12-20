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
package org.eulerframework.setting;

import com.google.common.base.Ticker;
import com.google.common.cache.CacheBuilder;
import com.google.common.cache.CacheLoader;
import com.google.common.cache.LoadingCache;
import com.google.common.util.concurrent.UncheckedExecutionException;
import org.jspecify.annotations.Nullable;
import org.springframework.util.Assert;

import java.time.Duration;
import java.util.Objects;
import java.util.Optional;

/**
 * Default {@link SettingService} combining a pluggable {@link SettingStore},
 * {@link SettingSerializer}, Guava {@link LoadingCache} of deserialized values
 * (including absent-key caching within {@code cacheTtl} so unconfigured hot
 * paths do not hammer the underlying store), and {@link SettingChangeNotifier}.
 */
public class DefaultSettingService implements SettingService {

    public static final Duration DEFAULT_CACHE_TTL = Duration.ofSeconds(5);
    public static final long DEFAULT_MAXIMUM_CACHE_SIZE = 1024L;

    private record TypedCacheKey(SettingId id, Class<?> type) {
    }

    private final SettingStore store;
    private final SettingSerializer serializer;
    private final SettingChangeNotifier changeNotifier;
    private final LoadingCache<TypedCacheKey, Optional<Object>> cache;

    public DefaultSettingService(SettingStore store) {
        this(store, new JacksonSettingSerializer(), new LocalSettingChangeNotifier(),
                DEFAULT_CACHE_TTL, DEFAULT_MAXIMUM_CACHE_SIZE, Ticker.systemTicker());
    }

    public DefaultSettingService(SettingStore store,
                                 SettingSerializer serializer,
                                 SettingChangeNotifier changeNotifier,
                                 Duration cacheTtl) {
        this(store, serializer, changeNotifier, cacheTtl, DEFAULT_MAXIMUM_CACHE_SIZE, Ticker.systemTicker());
    }

    public DefaultSettingService(SettingStore store,
                                 SettingSerializer serializer,
                                 SettingChangeNotifier changeNotifier,
                                 Duration cacheTtl,
                                 long maximumCacheSize,
                                 Ticker ticker) {
        this.store = Objects.requireNonNull(store, "store must not be null");
        this.serializer = Objects.requireNonNull(serializer, "serializer must not be null");
        this.changeNotifier = Objects.requireNonNull(changeNotifier, "changeNotifier must not be null");
        Objects.requireNonNull(cacheTtl, "cacheTtl must not be null");
        Objects.requireNonNull(ticker, "ticker must not be null");
        if (cacheTtl.isNegative()) {
            throw new IllegalArgumentException("cacheTtl must not be negative");
        }
        if (maximumCacheSize <= 0L) {
            throw new IllegalArgumentException("maximumCacheSize must be positive");
        }

        this.cache = CacheBuilder.newBuilder()
                .expireAfterWrite(cacheTtl)
                .maximumSize(maximumCacheSize)
                .ticker(ticker)
                .build(new CacheLoader<>() {
                    @Override
                    public Optional<Object> load(TypedCacheKey cacheKey) {
                        SettingEntry entry = store.find(cacheKey.id().namespace(), cacheKey.id().key());
                        if (entry == null) {
                            return Optional.empty();
                        }
                        Object parsed = serializer.deserialize(entry.value(), cacheKey.type());
                        return Optional.of(parsed);
                    }
                });

        this.changeNotifier.subscribe(this::evict);
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> @Nullable T get(String namespace, String key, Class<T> type) {
        Assert.notNull(type, "type must not be null");
        TypedCacheKey cacheKey = new TypedCacheKey(new SettingId(namespace, key), type);
        try {
            Optional<Object> cached = this.cache.getUnchecked(cacheKey);
            return (T) cached.orElse(null);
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
    public <T> @Nullable T getDirect(String namespace, String key, Class<T> type) {
        SettingId id = new SettingId(namespace, key);
        Assert.notNull(type, "type must not be null");
        SettingEntry entry = this.store.find(id.namespace(), id.key());
        if (entry == null) {
            return null;
        }
        return this.serializer.deserialize(entry.value(), type);
    }

    @Override
    public <T> boolean putIfAbsent(String namespace, String key, T initialValue) {
        SettingId id = new SettingId(namespace, key);
        Assert.notNull(initialValue, "initialValue must not be null");
        String raw = this.serializer.serialize(initialValue);
        boolean inserted = this.store.putIfAbsent(id.namespace(), id.key(), raw);
        if (inserted) {
            evict(id.namespace(), id.key());
            this.changeNotifier.publishChange(id.namespace(), id.key());
        }
        return inserted;
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> T put(String namespace, String key, T value) {
        SettingId id = new SettingId(namespace, key);
        Assert.notNull(value, "value must not be null");
        String raw = this.serializer.serialize(value);
        SettingEntry persisted = this.store.put(id.namespace(), id.key(), raw);
        evict(id.namespace(), id.key());
        this.changeNotifier.publishChange(id.namespace(), id.key());
        return (T) this.serializer.deserialize(persisted.value(), value.getClass());
    }

    @Override
    public boolean delete(String namespace, String key) {
        SettingId id = new SettingId(namespace, key);
        boolean deleted = this.store.delete(id.namespace(), id.key());
        evict(id.namespace(), id.key());
        if (deleted) {
            this.changeNotifier.publishChange(id.namespace(), id.key());
        }
        return deleted;
    }

    @Override
    public void evict(String namespace, String key) {
        SettingId target = new SettingId(namespace, key);
        this.cache.asMap().keySet().removeIf(k -> k.id().equals(target));
    }

    @Override
    public void evictAll() {
        this.cache.invalidateAll();
    }
}

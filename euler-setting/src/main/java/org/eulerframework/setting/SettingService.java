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

import org.jspecify.annotations.Nullable;

import java.util.Objects;

/**
 * High-level typed runtime setting facade consumed by framework modules and
 * application components.
 *
 * <p>Combines a pluggable {@link SettingStore}, a {@link SettingSerializer},
 * in-memory caching of deserialized objects (for zero-parse hot-path lookups),
 * and {@link SettingChangeNotifier}-driven cache eviction.
 */
public interface SettingService {

    /**
     * Reads a typed setting value from the cache (loading and deserializing
     * from {@link SettingStore} on cache miss or TTL expiration), or returns
     * {@code null} when absent.
     *
     * <p>Intended for high-frequency runtime hot paths (such as per-field
     * encryption dispatch).
     */
    <T> @Nullable T get(String namespace, String key, Class<T> type);

    /**
     * Convenience wrapper over {@link #get(String, String, Class)} returning
     * {@code defaultValue} when the setting is absent.
     */
    default <T> T getOrDefault(String namespace, String key, Class<T> type, T defaultValue) {
        Objects.requireNonNull(defaultValue, "defaultValue must not be null");
        T value = get(namespace, key, type);
        return value != null ? value : defaultValue;
    }

    /**
     * Reads and deserializes a typed setting value directly from the underlying
     * {@link SettingStore}, bypassing any local TTL cache.
     *
     * <p>Intended for administrative management endpoints that require
     * immediate strong consistency across clustered nodes.
     */
    <T> @Nullable T getDirect(String namespace, String key, Class<T> type);

    /**
     * Convenience wrapper over {@link #getDirect(String, String, Class)}
     * returning {@code defaultValue} when absent.
     */
    default <T> T getDirectOrDefault(String namespace, String key, Class<T> type, T defaultValue) {
        Objects.requireNonNull(defaultValue, "defaultValue must not be null");
        T value = getDirect(namespace, key, type);
        return value != null ? value : defaultValue;
    }

    /**
     * Atomically seeds {@code initialValue} under {@code (namespace, key)} only
     * when no value is currently persisted ({@code insert-if-absent}).
     *
     * @return {@code true} if inserted, {@code false} if an existing value was
     *         preserved
     */
    <T> boolean putIfAbsent(String namespace, String key, T initialValue);

    /**
     * Persists {@code value} under {@code (namespace, key)}, evicts cached
     * entries, and publishes a change event via {@link SettingChangeNotifier}.
     */
    <T> T put(String namespace, String key, T value);

    /**
     * Deletes the setting under {@code (namespace, key)}, evicts cached
     * entries, and publishes a change event if an entry was removed.
     */
    boolean delete(String namespace, String key);

    /**
     * Explicitly evicts local cached entries for {@code (namespace, key)}.
     */
    void evict(String namespace, String key);

    /**
     * Explicitly evicts all local cached entries.
     */
    void evictAll();
}

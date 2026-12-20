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

import java.util.List;

/**
 * Low-level pluggable storage SPI for runtime settings.
 *
 * <p>Operates strictly on raw {@link String} values keyed by
 * {@code (namespace, key)} without coupling to serialization formats, caching,
 * or domain validation. Framework consumers can provide custom
 * {@code SettingStore} beans (such as Redis, MongoDB, JPA, Consul, Etcd, or
 * Nacos) while reusing {@link DefaultSettingService} for typed serialization,
 * Guava TTL caching, and change notifications.
 */
public interface SettingStore {

    /**
     * Finds a persisted setting entry by {@code (namespace, key)}, or returns
     * {@code null} when absent.
     */
    @Nullable SettingEntry find(String namespace, String key);

    /**
     * Lists all persisted setting entries under {@code namespace}.
     */
    List<SettingEntry> findByNamespace(String namespace);

    /**
     * Atomically inserts {@code rawValue} under {@code (namespace, key)} only
     * when no entry currently exists ({@code insert-if-absent} semantics for
     * bootstrap seeding).
     *
     * @return {@code true} if inserted, {@code false} if an entry already
     *         existed and was left untouched
     */
    boolean putIfAbsent(String namespace, String key, String rawValue);

    /**
     * Inserts or overwrites {@code rawValue} under {@code (namespace, key)} and
     * returns the persisted {@link SettingEntry}.
     */
    SettingEntry put(String namespace, String key, String rawValue);

    /**
     * Deletes the setting entry under {@code (namespace, key)} if present.
     *
     * @return {@code true} if an entry existed and was deleted, {@code false} otherwise
     */
    boolean delete(String namespace, String key);
}

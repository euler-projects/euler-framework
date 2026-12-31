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

/**
 * Runtime lookup and optional persistence SPI for the active
 * {@link DataEncryptionPolicy} consumed by {@code DelegatingTextEncryptor} and
 * managed by {@code DataEncryptionManagementEndpoint}.
 *
 * <p>Built-in implementations:
 * <ul>
 *   <li>{@link InMemoryDataEncryptionPolicySource} &mdash; thread-safe
 *       in-memory policy holder requiring no external storage.</li>
 *   <li>{@link SettingStoreDataEncryptionPolicySource} &mdash; persistent
 *       policy store backed directly by {@code euler-setting}'s
 *       {@link org.eulerframework.setting.SettingStore} with a short-lived
 *       local TTL cache on the hot path.</li>
 * </ul>
 */
@FunctionalInterface
public interface DataEncryptionPolicySource {

    /**
     * Returns the current {@link DataEncryptionPolicy} governing new writes
     * (may be served from a short-lived local cache on the hot path).
     */
    DataEncryptionPolicy getPolicy();

    /**
     * Reads the current {@link DataEncryptionPolicy} directly from the backing
     * store, bypassing any local TTL cache. Intended for administrative reads.
     */
    default DataEncryptionPolicy loadPolicy() {
        return getPolicy();
    }

    /**
     * Persists {@code policy} as the active data-encryption policy and
     * invalidates any local cache.
     *
     * @param policy immutable policy snapshot to persist
     * @return the persisted {@link DataEncryptionPolicy}
     * @throws UnsupportedOperationException if this policy source is read-only
     */
    default DataEncryptionPolicy savePolicy(DataEncryptionPolicy policy) {
        throw new UnsupportedOperationException("This DataEncryptionPolicySource is read-only");
    }

    /**
     * Seeds {@code initialPolicy} only when no policy has been persisted yet
     * ({@code insert-if-absent} bootstrap semantics).
     *
     * @param initialPolicy the initial policy snapshot to persist when absent
     * @return {@code true} if inserted, {@code false} if an existing policy was
     *         preserved or seeding is not supported
     */
    default boolean initializeIfAbsent(DataEncryptionPolicy initialPolicy) {
        return false;
    }
}

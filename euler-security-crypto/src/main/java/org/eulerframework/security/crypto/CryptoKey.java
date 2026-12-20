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

import org.jspecify.annotations.Nullable;

/**
 * Service-layer and web-facing DTO representation of a managed cryptographic
 * key, deliberately separated from the internal runtime {@link KeyEntry}
 * snapshot so raw secret {@code byte[]} key material never crosses management
 * or HTTP boundaries.
 *
 * <p>Following the same design philosophy as {@code EulerOAuth2Client} and
 * {@code AppAttestApp}, nullable getters support partial-update ({@code PATCH})
 * semantics via {@link KeyManageService#patchKey(CryptoKey)}: fields left
 * {@code null} denote "unspecified; preserve the persisted value".
 */
public interface CryptoKey {

    /**
     * Returns the globally unique key identifier across all algorithms.
     *
     * @return the key identifier, or {@code null} when unspecified
     */
    @Nullable String getKid();

    /**
     * Returns the canonical JWA algorithm identifier (for example {@code "A256GCM"}).
     *
     * @return the algorithm identifier, or {@code null} when unspecified
     */
    @Nullable String getAlg();

    /**
     * Returns the lifecycle availability status ({@link KeyStatus#ACTIVE} or
     * {@link KeyStatus#DISABLED}).
     *
     * @return the key status, or {@code null} when unspecified
     */
    @Nullable KeyStatus getStatus();

    /**
     * Hydrates this DTO's metadata from an immutable {@link KeyEntry} snapshot,
     * deliberately omitting secret {@link KeyEntry#material()}.
     *
     * @param keyEntry the internal runtime key snapshot to read metadata from
     */
    void reloadKeyEntry(KeyEntry keyEntry);
}

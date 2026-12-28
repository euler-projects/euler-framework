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

import org.eulerframework.security.jwk.IllegalKeyStateTransitionException;
import org.eulerframework.security.jwk.JwkMetadata;
import org.eulerframework.security.jwk.JwkRepository;
import org.eulerframework.security.jwk.KeyNotFoundException;
import org.jspecify.annotations.Nullable;

import java.time.Duration;
import java.util.List;

/**
 * Lifecycle-aware management service for the persistent default
 * data-encryption policy, decoupled from key-store management so
 * {@link JwkRepository} remains a general-purpose key store.
 *
 * <h2>Model separation</h2>
 * <ul>
 *   <li>{@link DataEncryptionPolicy} (and {@link DefaultDataEncryptionPolicy})
 *       is the web-facing DTO supporting full ({@code PUT}) and partial
 *       ({@code PATCH}) updates.</li>
 *   <li>{@link DataEncryptionSpec} is the immutable runtime snapshot bridged
 *       through {@link ManagedDataEncryptionPolicySource} onto
 *       {@link org.eulerframework.security.crypto.DelegatingDataCipher}.</li>
 * </ul>
 */
public interface DataEncryptionManageService {

    /**
     * Seeds the initial {@link DataEncryptionSpec} only if no policy has been
     * persisted yet ({@code insert-if-absent} bootstrap semantics).
     *
     * @param initialSpec the initial policy snapshot to persist when absent
     * @return {@code true} if inserted, {@code false} if a persisted policy
     *         already existed and was left untouched
     */
    boolean initializePolicyIfAbsent(DataEncryptionSpec initialSpec);

    /**
     * Returns the persisted data-encryption policy DTO (defaulting to a
     * disabled policy DTO when none has been persisted yet).
     */
    DataEncryptionPolicy loadPolicy();

    /**
     * Loads the internal immutable runtime {@link DataEncryptionSpec} snapshot
     * (defaulting to {@link DataEncryptionSpec#DISABLED} when none has been
     * persisted yet).
     */
    DataEncryptionSpec loadPolicySpec();

    /**
     * Replaces the data-encryption policy using full-overwrite semantics
     * (mirroring HTTP {@code PUT}).
     *
     * <ul>
     *   <li>{@link DataEncryptionPolicy#getEnabled() enabled} is required
     *       (non-{@code null}).</li>
     *   <li>When {@code enabled == false}, {@code alg} and {@code kid} are
     *       cleared to {@code null} (plaintext mode).</li>
     *   <li>When {@code enabled == true}, {@code kid} is required and must
     *       reference an existing {@link org.eulerframework.security.jwk.JwkStatus#ACTIVE}
     *       key in {@link JwkRepository} whose algorithm is supported for
     *       data encryption (and matches {@code alg} if supplied).</li>
     * </ul>
     *
     * @param policy the full policy DTO
     * @return the persisted policy DTO
     * @throws KeyNotFoundException               if {@code kid} does not exist
     * @throws IllegalKeyStateTransitionException if {@code kid} is not {@code ACTIVE}
     * @throws IllegalArgumentException           if inputs are missing or algorithm mismatches
     */
    DataEncryptionPolicy updatePolicy(DataEncryptionPolicy policy);

    /**
     * Partially updates the data-encryption policy (mirroring HTTP {@code PATCH}):
     * fields left {@code null} on {@code policy} preserve the currently persisted
     * state, subject to the same invariants as {@link #updatePolicy(DataEncryptionPolicy)}.
     *
     * @param policy the partial policy DTO
     * @return the persisted policy DTO
     * @throws KeyNotFoundException               if the resulting {@code kid} does not exist
     * @throws IllegalKeyStateTransitionException if the resulting {@code kid} is not {@code ACTIVE}
     * @throws IllegalArgumentException           if inputs are missing or algorithm mismatches
     */
    DataEncryptionPolicy patchPolicy(DataEncryptionPolicy policy);

    /**
     * Returns the ordered list of supported JWA data-encryption algorithm
     * identifiers (for example {@code ["A128GCM", ..., "A256GCM", ...]}).
     */
    List<String> supportedAlgorithms();

    /**
     * Lists non-secret metadata ({@link JwkMetadata}) for keys currently
     * eligible to be bound to the data-encryption policy (i.e.
     * {@link org.eulerframework.security.jwk.JwkStatus#ACTIVE}, carrying
     * secret key material, and using one of {@link #supportedAlgorithms()}),
     * optionally filtered by algorithm identifier (case-insensitive). When
     * {@code alg} is {@code null} or blank, eligible keys across all supported
     * algorithms are returned.
     */
    List<JwkMetadata> listAvailableKeys(@Nullable String alg);

    /**
     * Convenience overload returning all eligible data-encryption keys across
     * all supported algorithms.
     */
    default List<JwkMetadata> listAvailableKeys() {
        return listAvailableKeys(null);
    }

    /**
     * Adapts this management service into a runtime
     * {@link DataEncryptionPolicySource}, seeding {@code initialSpec} when
     * enabled and absent. Implementations that already maintain their own cache
     * (such as {@link SettingDataEncryptionManageService}) may override this
     * method to avoid double caching.
     */
    default DataEncryptionPolicySource toPolicySource(DataEncryptionSpec initialSpec, Duration cacheTtl) {
        return new ManagedDataEncryptionPolicySource(this, initialSpec, cacheTtl);
    }
}

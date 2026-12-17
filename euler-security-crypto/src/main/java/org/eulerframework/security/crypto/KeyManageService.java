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

import java.util.List;

/**
 * Lifecycle-aware management service for persistent data-encryption keys
 * (DEKs), aligned with {@code EulerOAuth2ClientService}.
 *
 * <h2>Model separation</h2>
 * <ul>
 *   <li>{@link CryptoKey} (and its pure-POJO implementation
 *       {@link DefaultCryptoKey}) is the management and web-layer DTO carrying
 *       only non-secret key metadata ({@code kid}, {@code alg}, {@code status},
 *       {@code primary}).</li>
 *   <li>{@link KeyEntry} is the internal runtime snapshot holding raw
 *       {@code byte[]} key material, consumed exclusively by bootstrap seeding
 *       ({@link #createKey(KeyEntry)}) and the {@link ManagedKeyRepository}
 *       bridge ({@link #loadKeyEntryByKid(String)},
 *       {@link #loadPrimaryKeyEntry(String)}).</li>
 *   <li>Direct {@code createKey(CryptoKey)} is intentionally NOT supported
 *       because {@link CryptoKey} carries no key material; server-minted keys
 *       are created via {@link #generateKey(String, String, boolean)}.</li>
 * </ul>
 *
 * <p>Key identifiers ({@code kid}) are globally unique across all algorithms.
 * Multiple keys under the same algorithm may hold {@link KeyStatus#ACTIVE}
 * simultaneously, while each algorithm may independently designate at most one
 * {@code ACTIVE} key with {@code primary=true}.
 */
public interface KeyManageService {

    /**
     * Persists a fully-assembled internal {@link KeyEntry} (for example during
     * bootstrap seeding).
     *
     * <p>Direct creation from a {@link CryptoKey} DTO is intentionally omitted
     * because {@link CryptoKey} never carries secret key bytes; use
     * {@link #generateKey(String, String, boolean)} when minting a new key on
     * the server.
     *
     * @param entry the internal {@link KeyEntry} carrying raw key material
     * @return the persisted key metadata DTO
     * @throws KeyAlreadyExistsException        if {@code entry.kid()} already exists (under any algorithm)
     * @throws PrimaryKeyAlreadyExistsException if {@code entry.primary()} is {@code true} and a primary
     *                                          key already exists for {@code entry.alg()}
     */
    CryptoKey createKey(KeyEntry entry);

    /**
     * Generates fresh {@link KeyStatus#ACTIVE} key material on the server,
     * persists the resulting key, and returns its {@link CryptoKey} metadata
     * DTO.
     *
     * @param alg     target JWA content encryption algorithm identifier (e.g. {@code "A256GCM"})
     * @param kid     optional caller-chosen globally unique key identifier;
     *                auto-generated as a random UUID when {@code null} or blank
     * @param primary whether the newly generated key should be created as
     *                {@code alg}'s primary key (allowed only when no primary
     *                key currently exists for {@code alg}; to rotate an
     *                existing primary key, generate with {@code primary=false}
     *                and promote via {@link #patchKey(CryptoKey)})
     * @return the newly created key metadata DTO
     * @throws KeyAlreadyExistsException        if {@code kid} already exists (under any algorithm)
     * @throws PrimaryKeyAlreadyExistsException if {@code primary} is {@code true} and a primary key
     *                                          already exists for {@code alg}
     */
    CryptoKey generateKey(String alg, @Nullable String kid, boolean primary);

    /**
     * Convenience overload of {@link #generateKey(String, String, boolean)}
     * that auto-generates a random UUID {@code kid} with {@code primary=false}.
     */
    default CryptoKey generateKey(String alg) {
        return generateKey(alg, null, false);
    }

    /**
     * Loads a key's metadata DTO by its globally unique {@code kid}, or returns
     * {@code null} when not found.
     */
    @Nullable CryptoKey loadKeyByKid(String kid);

    /**
     * Lists stored key metadata DTOs, optionally filtered by algorithm
     * identifier (case-insensitive). When {@code alg} is {@code null} or blank,
     * keys across all algorithms are returned.
     */
    List<CryptoKey> listKeys(@Nullable String alg);

    /**
     * Loads the internal runtime {@link KeyEntry} snapshot (including unwrapped
     * key material) by its globally unique {@code kid} regardless of
     * {@link KeyStatus}, or returns {@code null} when not found.
     *
     * <p>Reserved for {@link ManagedKeyRepository} runtime bridging rather than
     * web-layer interaction.
     */
    @Nullable KeyEntry loadKeyEntryByKid(String kid);

    /**
     * Loads the designated primary internal runtime {@link KeyEntry} snapshot
     * (including unwrapped key material) for {@code alg}, or returns
     * {@code null} when no primary key exists for that algorithm.
     *
     * <p>Reserved for {@link ManagedKeyRepository} runtime bridging rather than
     * web-layer interaction.
     *
     * @throws PrimaryKeyAlreadyExistsException if the underlying store holds multiple primary keys for {@code alg}
     */
    @Nullable KeyEntry loadPrimaryKeyEntry(String alg);

    /**
     * Updates an existing key using full-overwrite (replace) semantics on its
     * mutable metadata ({@link CryptoKey#getStatus() status} and
     * {@link CryptoKey#getPrimary() primary}), mirroring HTTP {@code PUT}.
     *
     * <p>The target key is located by {@link CryptoKey#getKid() kid}.
     * {@code status} is required (non-{@code null}), while a {@code null}
     * {@code primary} value is treated as {@code false}. Key material and
     * {@code alg} are immutable (if {@code alg} is non-{@code null} on
     * {@code key}, it must match the persisted algorithm).
     *
     * @param key the key DTO carrying the updated state
     * @throws KeyNotFoundException               if {@code key.getKid()} does not exist
     * @throws IllegalKeyStateTransitionException if the requested state violates invariants
     */
    void updateKey(CryptoKey key);

    /**
     * Updates an existing key using patch semantics (mirroring HTTP
     * {@code PATCH}): only fields carrying a non-{@code null} value on
     * {@code key} ({@link CryptoKey#getStatus() status} and/or
     * {@link CryptoKey#getPrimary() primary}) are applied; {@code null} fields
     * leave the persisted state unchanged.
     *
     * <ul>
     *   <li>Setting {@code primary=true} requires the resulting status to be
     *       {@link KeyStatus#ACTIVE} and atomically clears {@code primary} on
     *       any previous primary key belonging to the same algorithm.</li>
     *   <li>Clearing {@code primary=false} directly, or transitioning the
     *       current primary key to {@link KeyStatus#DISABLED}, is rejected —
     *       promote a replacement {@code ACTIVE} key of the same algorithm to
     *       primary first.</li>
     * </ul>
     *
     * @param key the key DTO carrying the fields to patch (must specify {@link CryptoKey#getKid()})
     * @throws KeyNotFoundException               if {@code key.getKid()} does not exist
     * @throws IllegalKeyStateTransitionException if the requested state change violates invariants
     */
    void patchKey(CryptoKey key);

    /**
     * Physically deletes a non-primary key by its globally unique {@code kid}.
     *
     * @throws KeyNotFoundException               if {@code kid} does not exist
     * @throws IllegalKeyStateTransitionException if the key currently holds {@code primary=true}
     */
    void deleteKey(String kid);

    /**
     * Re-wraps every persisted DEK whose wrapped material is not yet protected
     * by the current primary Master Key (KEK), without altering DEK key
     * material, {@code kid}, {@link KeyStatus}, or {@code primary} flags.
     *
     * <p>Intended to be triggered explicitly after rolling out a new primary
     * KEK across all nodes so that retired KEK files can subsequently be
     * removed from the host.
     *
     * @return number of persisted keys that were re-wrapped
     */
    int rewrapKeys();
}

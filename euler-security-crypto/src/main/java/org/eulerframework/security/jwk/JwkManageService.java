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

import com.nimbusds.jose.jwk.JWK;
import org.jspecify.annotations.Nullable;

import java.util.List;

/**
 * Unified lifecycle-aware management service for persistent RFC 7517 JWKs
 * (symmetric DEKs and asymmetric signing/encryption keys), aligned with
 * {@code EulerOAuth2ClientService}.
 *
 * <h2>Model separation</h2>
 * <ul>
 *   <li>{@link JwkMetadata} (and its pure-POJO implementation
 *       {@link DefaultJwkMetadata}) is the non-secret metadata and web-layer
 *       DTO carrying only non-secret JWK attributes ({@code kid}, {@code kty},
 *       {@code alg}, {@code use}, {@code iat}, {@code hasPrivate},
 *       {@code status}).</li>
 *   <li>Public-only reads ({@link #loadPublicJwkByKid(String)},
 *       {@link #listPublicJwks()}) read only plaintext {@code public_jwk}
 *       material without decrypting or loading private keys into memory.</li>
 *   <li>{@link JwkEntry} is the internal runtime snapshot holding the full
 *       Nimbus {@code JWK} (including private/secret material), consumed
 *       exclusively by bootstrap seeding / server-side key import
 *       ({@link #saveJwk(JwkEntry)}, {@link #updateJwk(JwkEntry)}) and the
 *       {@link ManagedJwkRepository} runtime bridge
 *       ({@link #loadJwkEntryByKid(String)},
 *       {@link #listJwkEntriesByStatus(JwkStatus)},
 *       {@link #listJwkEntries()}).</li>
 * </ul>
 */
public interface JwkManageService {

    /**
     * Generates a brand-new JWK according to the non-secret specification in
     * {@code spec} (required {@code alg}, optional {@code kid}, optional
     * initial {@code status}), persists it, and returns its non-secret
     * {@link JwkMetadata} descriptor.
     *
     * <p>Key material generation is owned by the {@code JwkManageService}
     * implementation itself (for example locally via a {@code JwkKeyGenerator}
     * or natively inside a remote KMS / HSM), keeping callers and web endpoints
     * decoupled from key generation details.
     *
     * @param spec non-secret generation parameters (must not be {@code null})
     * @return the persisted non-secret {@link JwkMetadata} descriptor
     * @throws KeyAlreadyExistsException     if the requested {@code kid} already exists
     * @throws IllegalArgumentException      if {@code spec} is missing required fields (such as {@code alg}) or contains invalid/unsupported parameters
     * @throws UnsupportedOperationException if this service does not support online key generation
     */
    default JwkMetadata generateJwk(JwkMetadata spec) {
        throw new UnsupportedOperationException(
                "Online JWK generation is not supported by " + getClass().getName());
    }

    /**
     * Persists a pre-assembled internal {@link JwkEntry} (for example during
     * bootstrap seeding or importing externally constructed key material).
     *
     * @param entry internal {@link JwkEntry} carrying full JWK material
     * @return the persisted non-secret {@link JwkMetadata} descriptor
     * @throws KeyAlreadyExistsException if {@code entry.kid()} already exists
     */
    JwkMetadata saveJwk(JwkEntry entry);

    /**
     * Loads a JWK's non-secret metadata descriptor by its globally unique
     * {@code kid} without decrypting key material, or returns {@code null} when
     * not found.
     */
    @Nullable JwkMetadata loadJwkByKid(String kid);

    /**
     * Lists stored JWK metadata descriptors without decrypting key material,
     * optionally filtered by algorithm identifier (case-insensitive). When
     * {@code alg} is {@code null} or blank, keys across all algorithms are
     * returned.
     */
    List<JwkMetadata> listJwks(@Nullable String alg);

    /**
     * Convenience overload returning all stored JWK metadata descriptors across
     * all algorithms without decrypting key material.
     */
    default List<JwkMetadata> listJwks() {
        return listJwks(null);
    }

    /**
     * Loads the public-only {@link JWK} ({@code !jwk.isPrivate()}) for
     * {@code kid} directly from the plaintext {@code public_jwk} column without
     * loading or decrypting private key material; returns {@code null} when not
     * found, when {@link JwkStatus#RETIRED}, or when the key has no public
     * half (e.g. symmetric {@code kty=oct}).
     */
    @Nullable JWK loadPublicJwkByKid(String kid);

    /**
     * Lists public-only {@link JWK}s ({@code !jwk.isPrivate()}) for all
     * non-{@link JwkStatus#RETIRED} entries carrying asymmetric public key
     * material, without loading or decrypting private keys into memory.
     */
    List<JWK> listPublicJwks();

    /**
     * Loads the internal runtime {@link JwkEntry} snapshot (including unwrapped
     * {@code JWK} material) by its globally unique {@code kid} regardless of
     * {@link JwkStatus}, or returns {@code null} when not found.
     *
     * <p>Reserved for {@link ManagedJwkRepository} runtime bridging rather than
     * web-layer interaction.
     */
    @Nullable JwkEntry loadJwkEntryByKid(String kid);

    /**
     * Loads internal runtime {@link JwkEntry} snapshots (including unwrapped
     * {@code JWK} material) strictly for entries matching {@code status},
     * avoiding decrypting private keys in other lifecycle states.
     */
    List<JwkEntry> listJwkEntriesByStatus(JwkStatus status);

    /**
     * Loads all internal runtime {@link JwkEntry} snapshots (including
     * unwrapped {@code JWK} material) across all {@link JwkStatus} values.
     */
    List<JwkEntry> listJwkEntries();

    /**
     * Updates an existing JWK using full-overwrite semantics on its mutable
     * metadata ({@link JwkMetadata#getStatus() status}), mirroring
     * HTTP {@code PUT}. Key material and {@code alg} are immutable.
     *
     * @throws KeyNotFoundException               if {@code jwk.getKid()} does not exist
     * @throws IllegalKeyStateTransitionException if the requested transition violates lifecycle invariants
     */
    void updateJwk(JwkMetadata jwk);

    /**
     * Full-replacement update from an internal {@link JwkEntry} snapshot
     * (replacing both key material and metadata), used by bootstrap upsert
     * flows.
     *
     * @throws KeyNotFoundException if {@code entry.kid()} does not exist
     */
    void updateJwk(JwkEntry entry);

    /**
     * Updates an existing JWK using patch semantics (mirroring HTTP
     * {@code PATCH}): only fields carrying a non-{@code null} value on
     * {@code jwk} ({@link JwkMetadata#getStatus() status}) are applied;
     * {@code null} fields leave the persisted state unchanged.
     *
     * @throws KeyNotFoundException               if {@code jwk.getKid()} does not exist
     * @throws IllegalKeyStateTransitionException if the requested transition violates lifecycle invariants
     */
    void patchJwk(JwkMetadata jwk);

    /**
     * Permanently deletes the JWK identified by {@code kid}.
     *
     * @throws KeyNotFoundException               if {@code kid} does not exist
     * @throws IllegalKeyStateTransitionException if the key's current lifecycle state forbids deletion
     */
    void deleteJwk(String kid);

    /**
     * Stable aggregate SHA-256 fingerprint of the current store, computed
     * without decrypting key material.
     */
    String getFingerprint();

    /**
     * Explicitly re-wraps all persisted JWKs whose encrypted {@code jwk}
     * envelope is not yet protected by the current active Master Key (KEK),
     * migrating them onto the active KEK without altering JWK material or
     * fingerprints. Public-only rows ({@code jwk IS NULL}) are skipped.
     *
     * @return the number of persisted JWKs that were re-wrapped
     */
    default int rewrapJwks() {
        return 0;
    }
}

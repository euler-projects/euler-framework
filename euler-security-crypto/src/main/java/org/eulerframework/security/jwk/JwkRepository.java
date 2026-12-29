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
import org.springframework.util.Assert;
import org.springframework.util.StringUtils;

import java.util.List;

/**
 * Read-only runtime lookup SPI for managed RFC 7517 JWKs (symmetric
 * {@code kty=oct} and asymmetric {@code RSA/EC/OKP}).
 *
 * <p>Key identifiers ({@code kid}) are globally unique within a repository
 * instance. Different business domains (such as data encryption vs. OAuth2 JWT
 * signing) instantiate separate {@code JwkRepository} instances backed by their
 * own isolated storage tables.
 *
 * <h2>Consumption patterns</h2>
 * <ul>
 *   <li><b>Point lookup by {@code kid}</b> ({@link #getJwk(String)},
 *       {@link #getJwk(String, String)}) &mdash; used on hot encryption,
 *       decryption, and KEK unwrap paths (e.g. {@code JweDataEncryptor},
 *       {@code JweJwkProtector}).</li>
 *   <li><b>Public-only reads</b> ({@link #getPublicJwk(String)},
 *       {@link #loadPublicJwks()}) &mdash; read only public key material without
 *       loading or decrypting private keys into memory.</li>
 *   <li><b>Non-secret metadata reads</b> ({@link #getMetadata(String)},
 *       {@link #loadMetadata(String)}, {@link #loadMetadata()}) &mdash; read
 *       only non-secret {@link JwkMetadata} descriptors (for policy validation
 *       and management UIs) without decrypting private or symmetric secret key
 *       material.</li>
 *   <li><b>Scoped full-entry loads &amp; fingerprint short-circuit</b>
 *       ({@link #loadByStatus(JwkStatus)}, {@link #loadAll()},
 *       {@link #fingerprint()}) &mdash; used by
 *       {@link org.eulerframework.security.jwk.source.RepositoryJwkSource} so
 *       only {@link JwkStatus#ACTIVE} signing keys ever have their private
 *       material decrypted into memory.</li>
 * </ul>
 */
public interface JwkRepository {

    /**
     * Returns the runtime-usable ({@link JwkEntry#canDecrypt()}, i.e.
     * {@link JwkStatus#ACTIVE} or {@link JwkStatus#DEPRECATED}) JWK identified
     * by its globally unique {@code kid}.
     *
     * <p>Throws {@link IllegalStateException} when no such key is registered or
     * when the key is not eligible for cryptographic use (for example
     * {@link JwkStatus#RETIRED}, {@link JwkStatus#PENDING}, or outside its
     * {@code nbf}/{@code exp} window). Callers performing new writes
     * (encryption or signing) MUST additionally assert
     * {@link JwkEntry#isActive()} (and {@link JwkEntry#hasPrivateKey()} when
     * private/secret material is required).
     */
    JwkEntry getJwk(String kid);

    /**
     * Returns the runtime-usable JWK identified by {@code kid} and verifies
     * that its algorithm matches {@code expectedAlg} (case-insensitively),
     * preventing cross-algorithm key confusion.
     */
    default JwkEntry getJwk(String expectedAlg, String kid) {
        Assert.hasText(expectedAlg, "expectedAlg must not be blank");
        JwkEntry entry = getJwk(kid);
        if (!entry.alg().equalsIgnoreCase(expectedAlg)) {
            throw new IllegalStateException("Key '" + kid + "' belongs to algorithm '"
                    + entry.alg() + "', expected '" + expectedAlg + "'");
        }
        return entry;
    }

    /**
     * Returns the public-only {@link JWK} ({@code !jwk.isPrivate()}) for
     * {@code kid} when the key exists, is not {@link JwkStatus#RETIRED} or
     * expired, and carries asymmetric public key material; returns {@code null}
     * otherwise (including for symmetric {@code kty=oct} keys).
     *
     * <p>Implementations MUST NOT load or decrypt private key material to serve
     * this method.
     */
    @Nullable JWK getPublicJwk(String kid);

    /**
     * Returns public-only {@link JWK}s ({@code !jwk.isPrivate()}) for all
     * non-{@link JwkStatus#RETIRED} entries carrying asymmetric public key
     * material, without loading or decrypting private keys into memory.
     */
    List<JWK> loadPublicJwks();

    /**
     * Returns non-secret {@link JwkMetadata} for {@code kid} across
     * any lifecycle {@link JwkStatus} without loading or decrypting private or
     * symmetric secret key material, or {@code null} when no such key exists.
     *
     * <p>Implementations backed by encrypted storage (such as
     * {@link ManagedJwkRepository}) MUST override this method to query
     * metadata directly without decrypting key material.
     */
    default @Nullable JwkMetadata getMetadata(String kid) {
        Assert.hasText(kid, "kid must not be blank");
        for (JwkEntry entry : loadAll()) {
            if (kid.equals(entry.kid())) {
                return DefaultJwkMetadata.from(entry);
            }
        }
        return null;
    }

    /**
     * Returns non-secret {@link JwkMetadata} for stored keys without
     * loading or decrypting private or symmetric secret key material,
     * optionally filtered by algorithm identifier (case-insensitive). When
     * {@code alg} is {@code null} or blank, metadata across all algorithms is
     * returned.
     *
     * <p>Implementations backed by encrypted storage (such as
     * {@link ManagedJwkRepository}) MUST override this method to query
     * metadata directly without decrypting key material.
     */
    default List<JwkMetadata> loadMetadata(@Nullable String alg) {
        String filter = StringUtils.hasText(alg) ? alg.trim() : null;
        return loadAll().stream()
                .filter(entry -> filter == null || entry.alg().equalsIgnoreCase(filter))
                .<JwkMetadata>map(DefaultJwkMetadata::from)
                .toList();
    }

    /**
     * Convenience overload returning non-secret {@link JwkMetadata}
     * for all stored keys across all algorithms without decrypting key
     * material.
     */
    default List<JwkMetadata> loadMetadata() {
        return loadMetadata(null);
    }

    /**
     * Returns an immutable snapshot of full {@link JwkEntry} instances matching
     * {@code status} (for example {@link JwkStatus#ACTIVE} for signing views),
     * avoiding decrypting private material of keys in other states.
     */
    List<JwkEntry> loadByStatus(JwkStatus status);

    /**
     * Returns an immutable snapshot of all currently known JWK entries across
     * all lifecycle {@link JwkStatus} values. Ordering is unspecified.
     */
    List<JwkEntry> loadAll();

    /**
     * Returns a stable aggregate SHA-256 fingerprint over the current store
     * state so full-set consumers (such as {@code RepositoryJwkSource}) can
     * short-circuit rebuilds when nothing has changed.
     */
    String fingerprint();
}

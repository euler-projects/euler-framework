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
package org.eulerframework.security.jwk.source;

import com.nimbusds.jose.KeySourceException;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.JWKSelector;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.KeyUse;
import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.proc.SecurityContext;
import org.eulerframework.security.jwk.JwkEntry;
import org.eulerframework.security.jwk.JwkRepository;
import org.eulerframework.security.jwk.JwkStatus;
import org.jspecify.annotations.NonNull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Nimbus {@link JWKSource} that projects a {@link JwkRepository} into a live
 * {@link JWKSet} cached in memory. The cache is refreshed only when
 * {@link #reload()} is invoked (explicitly by the management layer, implicitly
 * on the first {@link #get(JWKSelector, SecurityContext)} call), so callers
 * are responsible for driving reloads when the underlying repository
 * changes.
 *
 * <p>Reloads are idempotent: the repository's
 * {@link JwkRepository#fingerprint() fingerprint} is compared against the
 * current snapshot, and a matching fingerprint short-circuits the rebuild.
 * Concurrent reloads are serialized through a {@link ReentrantLock}.
 *
 * <h2>Two projections, one fingerprint, minimal private-key exposure</h2>
 * Every reload produces two {@link JWKSet} projections that share the same
 * fingerprint:
 * <ul>
 *     <li><b>publication</b> &mdash; served by this instance itself
 *         (implements {@link JWKSource}); feeds the {@code /oauth2/jwks}
 *         endpoint. Loaded exclusively via
 *         {@link JwkRepository#loadPublicJwks()} so no private key material
 *         is ever read or decrypted for publication, and {@code publicationJwks}
 *         never holds private keys in memory. Includes every non-expired
 *         {@link JwkStatus#PENDING}, {@link JwkStatus#ACTIVE} and
 *         {@link JwkStatus#DEPRECATED} signature public key, sorted by
 *         {@code kid}.</li>
 *     <li><b>signing</b> &mdash; served by {@link #signingJwkSource()}; feeds
 *         the {@code JwtEncoder}. Loaded strictly via
 *         {@link JwkRepository#loadByStatus(JwkStatus) loadByStatus(ACTIVE)}
 *         so private keys belonging to {@code PENDING}, {@code DEPRECATED},
 *         or {@code RETIRED} entries never enter JVM memory.</li>
 * </ul>
 */
public final class ManagedJwkSource implements JWKSource<SecurityContext> {
    private final static Logger LOGGER = LoggerFactory.getLogger(ManagedJwkSource.class);

    private final JwkRepository repository;
    private final ReentrantLock reloadLock = new ReentrantLock();

    private volatile LiveState state;

    private final JWKSource<SecurityContext> signingJwkSource = (jwkSelector, context) -> {
        if (this.state == null) {
            this.reload();
        }
        return jwkSelector.select(this.state.signingJwks());
    };

    public ManagedJwkSource(JwkRepository repository) {
        this.repository = repository;
    }

    @Override
    public List<JWK> get(JWKSelector jwkSelector, SecurityContext context) throws KeySourceException {
        if (this.state == null) {
            this.reload();
        }
        return jwkSelector.select(this.state.publicationJwks());
    }

    /**
     * Signing-only view over the same live state, restricted to
     * {@linkplain JwkEntry#isActive() active} entries with a private key.
     *
     * @return a {@link JWKSource} exposing only active signing candidates
     */
    public JWKSource<SecurityContext> signingJwkSource() {
        return this.signingJwkSource;
    }

    public void reload() {
        this.reloadLock.lock();
        try {
            String nextFingerprint = this.repository.fingerprint();
            LiveState current = this.state;
            if (current != null && current.fingerprint().equals(nextFingerprint)) {
                LOGGER.debug("Jwk source reload: fingerprint unchanged ({}), no-op", nextFingerprint);
                return;
            }

            Date now = new Date();
            // Publication view: read ONLY plaintext public_jwk material;
            // zero private keys are decrypted or held in publicationJwks.
            List<JWK> publicationJwks = this.repository.loadPublicJwks().stream()
                    .filter(jwk -> KeyUse.SIGNATURE.equals(jwk.getKeyUse()))
                    .filter(jwk -> jwk.getExpirationTime() == null || !jwk.getExpirationTime().before(now))
                    .sorted(Comparator.comparing(JWK::getKeyID))
                    .toList();

            // Signing view: fetch ONLY ACTIVE keys so PENDING / DEPRECATED /
            // RETIRED private keys are never decrypted into JVM memory.
            List<JWK> signingJwks = this.repository.loadByStatus(JwkStatus.ACTIVE).stream()
                    .filter(JwkEntry::isSignatureKey)
                    .filter(JwkEntry::isActive)
                    .filter(JwkEntry::hasPrivateKey)
                    .sorted(Comparator.comparing(JwkEntry::kid))
                    .map(JwkEntry::jwk)
                    .toList();

            LiveState next = new LiveState(
                    new JWKSet(publicationJwks),
                    new JWKSet(signingJwks),
                    nextFingerprint);

            this.state = next;

            if (LOGGER.isDebugEnabled()) {
                List<String> publicationKids = publicationJwks.stream().map(JWK::getKeyID).toList();
                List<String> signingKids = signingJwks.stream().map(JWK::getKeyID).toList();
                LOGGER.debug("Jwk source reload: fingerprint: {}, publication kids: {}, signing kids: {}",
                        next.fingerprint, publicationKids, signingKids);
            }
        } finally {
            this.reloadLock.unlock();
        }
    }


    record LiveState(@NonNull JWKSet publicationJwks,
                     @NonNull JWKSet signingJwks,
                     @NonNull String fingerprint) {
    }
}

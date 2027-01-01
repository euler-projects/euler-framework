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
package org.eulerframework.security.jwk.vault;

import com.nimbusds.jose.jwk.JWK;

/**
 * Envelope-protection SPI for safeguarding RFC 7517 {@link JWK} key material
 * (symmetric {@code kty=oct} or asymmetric {@code RSA/EC/OKP}) before it is
 * persisted to a database or external store.
 *
 * <p>The framework ships {@link JweJwkProtector} for local file/passphrase
 * master keys; cloud deployments may substitute an implementation backed by
 * AWS KMS, Alibaba Cloud KMS, or HashiCorp Vault Transit.
 *
 * <p>Implementations SHOULD emit a standard RFC 7517 §7 Encrypted JWK envelope
 * ({@code cty: "jwk+json"}) that AEAD-authenticates the full JWK payload
 * (including {@code kid} and {@code alg}) against tampering or cross-row
 * transplantation.
 */
public interface JwkProtector {

    /**
     * Wrap (encrypt) an RFC 7517 {@link JWK} under the current active
     * key-encryption key (KEK).
     */
    String wrap(JWK jwk);

    /**
     * Unwrap (decrypt) a previously {@link #wrap(JWK) wrapped} {@link JWK}.
     */
    JWK unwrap(String wrappedJwk);

    /**
     * Determine whether {@code wrappedJwk} was wrapped under a retired /
     * non-primary KEK and therefore needs to be re-wrapped during an explicit
     * KEK rotation ({@link org.eulerframework.security.jwk.JwkManageService#rewrapJwks()}).
     *
     * <p>Defaults to {@code true} so custom implementations that do not inspect
     * envelope headers re-wrap unconditionally when requested.
     */
    default boolean needsRewrap(String wrappedJwk) {
        return true;
    }

    /**
     * Re-wrap a previously {@link #wrap(JWK) wrapped} {@link JWK} under the
     * current active KEK.
     *
     * <p>Cloud KMS implementations (e.g. AWS KMS {@code ReEncrypt} or Vault
     * Transit {@code rewrap}) may override this method so raw key material
     * never enters process memory during KEK rotation.
     */
    default String rewrap(String wrappedJwk) {
        return wrap(unwrap(wrappedJwk));
    }
}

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

/**
 * Unified lifecycle status for managed RFC 7517 JWKs (both symmetric encryption
 * keys {@code kty=oct} and asymmetric signing/encryption keys
 * {@code RSA/EC/OKP}), tracked orthogonally to key material presence
 * ({@link JwkEntry#hasPrivateKey()}).
 *
 * <h2>Runtime semantics across domains</h2>
 * <ul>
 *   <li>{@link #PENDING} &mdash; pre-warming phase: published on public
 *       {@code /jwks} endpoints so verifiers can warm caches, but barred from
 *       new signing and new data encryption.</li>
 *   <li>{@link #ACTIVE} &mdash; fully operational: eligible for new writes
 *       (encryption / signing when private or secret key material is present),
 *       decryption / verification, and {@code /jwks} publication.</li>
 *   <li>{@link #DEPRECATED} &mdash; phased-out / read-only: barred from new
 *       encryption and new signing, while still eligible to decrypt historical
 *       ciphertexts or verify historical tokens (and still published on
 *       {@code /jwks}).</li>
 *   <li>{@link #RETIRED} &mdash; retired / archived: completely withdrawn
 *       from encryption, decryption, signing, verification, and {@code /jwks}
 *       publication. Serves as a safe archive state prior to physical
 *       deletion.</li>
 * </ul>
 */
public enum JwkStatus {

    /** Published for verifier cache pre-warming, not yet used for signing or encryption. */
    PENDING,

    /** Fully operational: eligible for encryption/decryption, signing/verification, and publication. */
    ACTIVE,

    /** Phased-out: barred from new encryption/signing, still eligible to decrypt historical ciphertexts or verify historical tokens. */
    DEPRECATED,

    /** Retired / archived: withdrawn from all cryptographic operations and from published JWK sets. */
    RETIRED
}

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
package org.eulerframework.security.crypto.keygen;

import com.nimbusds.jose.jwk.JWK;

import java.util.UUID;

/**
 * Generator for fresh RFC 7517 {@link JWK} instances for a specific JWA
 * algorithm, structurally aligned with Spring Security's
 * {@link org.springframework.security.crypto.keygen.BytesKeyGenerator} and
 * {@link org.springframework.security.crypto.keygen.StringKeyGenerator}.
 *
 * <p>Implementations are responsible strictly for cryptographic key generation
 * and RFC 7517 JWK metadata ({@code kty}, {@code alg}, {@code use},
 * {@code kid}, {@code iat}); lifecycle status and persistence are outside the
 * scope of this SPI.
 *
 * @see JwkKeyGenerators
 * @see SymmetricJwkKeyGenerator
 * @see RsaJwkKeyGenerator
 * @see EcJwkKeyGenerator
 */
public interface JwkKeyGenerator {

    /**
     * Canonical JWA algorithm identifier produced by this generator (for example
     * {@code "A256GCM"}, {@code "RS256"}, or {@code "ES256"}).
     */
    String getAlgorithm();

    /**
     * Generate a fresh {@link JWK} assigned the supplied {@code kid}.
     *
     * @param kid non-blank RFC 7517 key identifier
     * @return newly generated {@link JWK} carrying private/secret material
     */
    JWK generateKey(String kid);

    /**
     * Generate a fresh {@link JWK} assigned a randomly generated UUID
     * {@code kid}.
     */
    default JWK generateKey() {
        return generateKey(UUID.randomUUID().toString());
    }
}

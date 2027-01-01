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

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.KeyUse;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import org.springframework.util.Assert;

import java.security.SecureRandom;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Date;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * {@link JwkKeyGenerator} producing asymmetric RFC 7517 {@link RSAKey}
 * ({@code kty=RSA}) key pairs for a fixed RSA JWS algorithm
 * ({@code RS256/384/512}, {@code PS256/384/512}).
 */
public final class RsaJwkKeyGenerator implements JwkKeyGenerator {

    /** Standard RSA JWS algorithms supported out of the box. */
    public static final List<JWSAlgorithm> SUPPORTED_ALGORITHMS = List.of(
            JWSAlgorithm.RS256,
            JWSAlgorithm.RS384,
            JWSAlgorithm.RS512,
            JWSAlgorithm.PS256,
            JWSAlgorithm.PS384,
            JWSAlgorithm.PS512
    );

    public static final int DEFAULT_KEY_SIZE = 2048;
    public static final int MIN_KEY_SIZE = 2048;

    private final JWSAlgorithm algorithm;
    private final int keySize;
    private final KeyUse keyUse;
    private final SecureRandom secureRandom;

    public RsaJwkKeyGenerator(JWSAlgorithm algorithm) {
        this(algorithm, DEFAULT_KEY_SIZE, KeyUse.SIGNATURE, new SecureRandom());
    }

    public RsaJwkKeyGenerator(JWSAlgorithm algorithm, int keySize) {
        this(algorithm, keySize, KeyUse.SIGNATURE, new SecureRandom());
    }

    public RsaJwkKeyGenerator(JWSAlgorithm algorithm,
                              int keySize,
                              KeyUse keyUse,
                              SecureRandom secureRandom) {
        Objects.requireNonNull(algorithm, "algorithm must not be null");
        Assert.isTrue(JWSAlgorithm.Family.RSA.contains(algorithm),
                () -> "Unsupported RSA JWS algorithm: " + algorithm);
        Assert.isTrue(keySize >= MIN_KEY_SIZE,
                () -> "RSA keySize must be at least " + MIN_KEY_SIZE + " bits, got: " + keySize);
        this.algorithm = algorithm;
        this.keySize = keySize;
        this.keyUse = Objects.requireNonNull(keyUse, "keyUse must not be null");
        this.secureRandom = Objects.requireNonNull(secureRandom, "secureRandom must not be null");
    }

    @Override
    public String getAlgorithm() {
        return this.algorithm.getName();
    }

    public int getKeySize() {
        return this.keySize;
    }

    @Override
    public RSAKey generateKey(String kid) {
        Assert.hasText(kid, "kid must not be blank");
        Date iat = Date.from(Instant.now().truncatedTo(ChronoUnit.SECONDS));
        try {
            return new RSAKeyGenerator(this.keySize)
                    .secureRandom(this.secureRandom)
                    .keyID(kid)
                    .algorithm(this.algorithm)
                    .keyUse(this.keyUse)
                    .issueTime(iat)
                    .generate();
        }
        catch (JOSEException ex) {
            throw new IllegalStateException("Failed to generate RSA JWK for algorithm '" + this.algorithm + "'", ex);
        }
    }

    @Override
    public RSAKey generateKey() {
        return generateKey(UUID.randomUUID().toString());
    }
}

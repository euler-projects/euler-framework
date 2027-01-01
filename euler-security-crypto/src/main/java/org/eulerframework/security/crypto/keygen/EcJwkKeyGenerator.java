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
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.KeyUse;
import com.nimbusds.jose.jwk.gen.ECKeyGenerator;
import org.springframework.util.Assert;

import java.security.SecureRandom;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Date;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * {@link JwkKeyGenerator} producing asymmetric RFC 7517 {@link ECKey}
 * ({@code kty=EC}) key pairs for a fixed ECDSA JWS algorithm
 * ({@code ES256}, {@code ES384}, {@code ES512}).
 */
public final class EcJwkKeyGenerator implements JwkKeyGenerator {

    /** Standard NIST ECDSA JWS algorithms supported out of the box. */
    public static final List<JWSAlgorithm> SUPPORTED_ALGORITHMS = List.of(
            JWSAlgorithm.ES256,
            JWSAlgorithm.ES384,
            JWSAlgorithm.ES512
    );

    private final JWSAlgorithm algorithm;
    private final Curve curve;
    private final KeyUse keyUse;
    private final SecureRandom secureRandom;

    public EcJwkKeyGenerator(JWSAlgorithm algorithm) {
        this(algorithm, resolveDefaultCurve(algorithm), KeyUse.SIGNATURE, new SecureRandom());
    }

    public EcJwkKeyGenerator(JWSAlgorithm algorithm, Curve curve) {
        this(algorithm, curve, KeyUse.SIGNATURE, new SecureRandom());
    }

    public EcJwkKeyGenerator(JWSAlgorithm algorithm,
                             Curve curve,
                             KeyUse keyUse,
                             SecureRandom secureRandom) {
        Objects.requireNonNull(algorithm, "algorithm must not be null");
        Assert.isTrue(JWSAlgorithm.Family.EC.contains(algorithm),
                () -> "Unsupported EC JWS algorithm: " + algorithm);
        this.algorithm = algorithm;
        this.curve = Objects.requireNonNull(curve, "curve must not be null");
        this.keyUse = Objects.requireNonNull(keyUse, "keyUse must not be null");
        this.secureRandom = Objects.requireNonNull(secureRandom, "secureRandom must not be null");
    }

    @Override
    public String getAlgorithm() {
        return this.algorithm.getName();
    }

    public Curve getCurve() {
        return this.curve;
    }

    @Override
    public ECKey generateKey(String kid) {
        Assert.hasText(kid, "kid must not be blank");
        Date iat = Date.from(Instant.now().truncatedTo(ChronoUnit.SECONDS));
        try {
            return new ECKeyGenerator(this.curve)
                    .secureRandom(this.secureRandom)
                    .keyID(kid)
                    .algorithm(this.algorithm)
                    .keyUse(this.keyUse)
                    .issueTime(iat)
                    .generate();
        }
        catch (JOSEException ex) {
            throw new IllegalStateException("Failed to generate EC JWK for algorithm '" + this.algorithm + "'", ex);
        }
    }

    @Override
    public ECKey generateKey() {
        return generateKey(UUID.randomUUID().toString());
    }

    private static Curve resolveDefaultCurve(JWSAlgorithm algorithm) {
        Objects.requireNonNull(algorithm, "algorithm must not be null");
        if (JWSAlgorithm.ES256.equals(algorithm)) {
            return Curve.P_256;
        }
        if (JWSAlgorithm.ES384.equals(algorithm)) {
            return Curve.P_384;
        }
        if (JWSAlgorithm.ES512.equals(algorithm)) {
            return Curve.P_521;
        }
        if (JWSAlgorithm.ES256K.equals(algorithm)) {
            return Curve.SECP256K1;
        }
        throw new IllegalArgumentException("Unsupported EC JWS algorithm: " + algorithm);
    }
}

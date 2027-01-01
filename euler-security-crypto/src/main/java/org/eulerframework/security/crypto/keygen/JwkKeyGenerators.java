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

import com.nimbusds.jose.EncryptionMethod;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.Curve;
import org.springframework.security.crypto.keygen.BytesKeyGenerator;
import org.springframework.util.Assert;

import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

/**
 * Factory for standard {@link JwkKeyGenerator} instances, structurally aligned
 * with Spring Security's
 * {@link org.springframework.security.crypto.keygen.KeyGenerators}.
 */
public final class JwkKeyGenerators {

    private JwkKeyGenerators() {
    }

    /**
     * Create a symmetric {@link SymmetricJwkKeyGenerator} for the given JWA
     * {@link EncryptionMethod} using a secure-random {@link BytesKeyGenerator}.
     */
    public static SymmetricJwkKeyGenerator symmetric(EncryptionMethod encryptionMethod) {
        return new SymmetricJwkKeyGenerator(encryptionMethod);
    }

    /**
     * Create a symmetric {@link SymmetricJwkKeyGenerator} for the given JWA
     * {@link EncryptionMethod} backed by a custom {@link BytesKeyGenerator}.
     */
    public static SymmetricJwkKeyGenerator symmetric(EncryptionMethod encryptionMethod,
                                                     BytesKeyGenerator bytesKeyGenerator) {
        return new SymmetricJwkKeyGenerator(encryptionMethod, bytesKeyGenerator);
    }

    /**
     * Create an {@link RsaJwkKeyGenerator} with the default 2048-bit key size.
     */
    public static RsaJwkKeyGenerator rsa(JWSAlgorithm algorithm) {
        return new RsaJwkKeyGenerator(algorithm);
    }

    /**
     * Create an {@link RsaJwkKeyGenerator} with an explicit key size in bits.
     */
    public static RsaJwkKeyGenerator rsa(JWSAlgorithm algorithm, int keySize) {
        return new RsaJwkKeyGenerator(algorithm, keySize);
    }

    /**
     * Create an {@link EcJwkKeyGenerator} using the standard curve mapped to
     * {@code algorithm} ({@code ES256 -> P-256}, {@code ES384 -> P-384},
     * {@code ES512 -> P-521}).
     */
    public static EcJwkKeyGenerator ec(JWSAlgorithm algorithm) {
        return new EcJwkKeyGenerator(algorithm);
    }

    /**
     * Create an {@link EcJwkKeyGenerator} with an explicit {@link Curve}.
     */
    public static EcJwkKeyGenerator ec(JWSAlgorithm algorithm, Curve curve) {
        return new EcJwkKeyGenerator(algorithm, curve);
    }

    /**
     * Create a {@link JwkKeyGenerator} for a standard JWA symmetric
     * ({@code A128GCM}, {@code A192GCM}, {@code A256GCM},
     * {@code A128CBC-HS256}, {@code A192CBC-HS384}, {@code A256CBC-HS512})
     * or asymmetric ({@code RS256/384/512}, {@code PS256/384/512},
     * {@code ES256/384/512}) algorithm identifier (matched case-insensitively).
     *
     * @throws IllegalArgumentException if {@code alg} is blank or unsupported
     */
    public static JwkKeyGenerator forAlgorithm(String alg) {
        Assert.hasText(alg, "alg must not be blank");
        String canonical = alg.trim().toUpperCase(Locale.ROOT);
        for (EncryptionMethod method : SymmetricJwkKeyGenerator.SUPPORTED_ENCRYPTION_METHODS) {
            if (method.getName().equalsIgnoreCase(canonical)) {
                return symmetric(method);
            }
        }
        for (JWSAlgorithm rsaAlg : RsaJwkKeyGenerator.SUPPORTED_ALGORITHMS) {
            if (rsaAlg.getName().equalsIgnoreCase(canonical)) {
                return rsa(rsaAlg);
            }
        }
        for (JWSAlgorithm ecAlg : EcJwkKeyGenerator.SUPPORTED_ALGORITHMS) {
            if (ecAlg.getName().equalsIgnoreCase(canonical)) {
                return ec(ecAlg);
            }
        }
        throw new IllegalArgumentException("Unsupported JWK generation algorithm '" + alg + "'");
    }

    /**
     * Create default symmetric {@link JwkKeyGenerator} instances for all JWA
     * content-encryption methods in {@link SymmetricJwkKeyGenerator#SUPPORTED_ENCRYPTION_METHODS}.
     */
    public static List<JwkKeyGenerator> symmetricDefaults() {
        return SymmetricJwkKeyGenerator.SUPPORTED_ENCRYPTION_METHODS.stream()
                .<JwkKeyGenerator>map(JwkKeyGenerators::symmetric)
                .toList();
    }

    /**
     * Create default asymmetric {@link JwkKeyGenerator} instances for all
     * algorithms in {@link RsaJwkKeyGenerator#SUPPORTED_ALGORITHMS} and
     * {@link EcJwkKeyGenerator#SUPPORTED_ALGORITHMS}.
     */
    public static List<JwkKeyGenerator> asymmetricDefaults() {
        return Stream.concat(
                RsaJwkKeyGenerator.SUPPORTED_ALGORITHMS.stream().<JwkKeyGenerator>map(JwkKeyGenerators::rsa),
                EcJwkKeyGenerator.SUPPORTED_ALGORITHMS.stream().<JwkKeyGenerator>map(JwkKeyGenerators::ec)
        ).toList();
    }

    /**
     * Create all built-in symmetric and asymmetric {@link JwkKeyGenerator}
     * instances.
     */
    public static List<JwkKeyGenerator> defaults() {
        return Stream.concat(symmetricDefaults().stream(), asymmetricDefaults().stream()).toList();
    }
}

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

import com.nimbusds.jose.Algorithm;
import com.nimbusds.jose.EncryptionMethod;
import com.nimbusds.jose.jwk.KeyUse;
import com.nimbusds.jose.jwk.OctetSequenceKey;
import org.springframework.security.crypto.keygen.BytesKeyGenerator;
import org.springframework.security.crypto.keygen.KeyGenerators;
import org.springframework.util.Assert;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Date;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * {@link JwkKeyGenerator} producing symmetric RFC 7517 {@link OctetSequenceKey}
 * ({@code kty=oct}) keys for a fixed JWA {@link EncryptionMethod}, backed by
 * Spring Security's {@link BytesKeyGenerator}.
 */
public final class SymmetricJwkKeyGenerator implements JwkKeyGenerator {

    /** Standard JWA symmetric {@link EncryptionMethod}s supported out of the box. */
    public static final List<EncryptionMethod> SUPPORTED_ENCRYPTION_METHODS = List.of(
            EncryptionMethod.A128GCM,
            EncryptionMethod.A192GCM,
            EncryptionMethod.A256GCM,
            EncryptionMethod.A128CBC_HS256,
            EncryptionMethod.A192CBC_HS384,
            EncryptionMethod.A256CBC_HS512
    );

    private final EncryptionMethod encryptionMethod;
    private final BytesKeyGenerator bytesKeyGenerator;
    private final KeyUse keyUse;

    public SymmetricJwkKeyGenerator(EncryptionMethod encryptionMethod) {
        this(encryptionMethod,
                KeyGenerators.secureRandom(requireKeyLengthBytes(encryptionMethod)),
                KeyUse.ENCRYPTION);
    }

    public SymmetricJwkKeyGenerator(EncryptionMethod encryptionMethod, BytesKeyGenerator bytesKeyGenerator) {
        this(encryptionMethod, bytesKeyGenerator, KeyUse.ENCRYPTION);
    }

    public SymmetricJwkKeyGenerator(EncryptionMethod encryptionMethod,
                                    BytesKeyGenerator bytesKeyGenerator,
                                    KeyUse keyUse) {
        int expectedBytes = requireKeyLengthBytes(encryptionMethod);
        Objects.requireNonNull(bytesKeyGenerator, "bytesKeyGenerator must not be null");
        Assert.isTrue(bytesKeyGenerator.getKeyLength() == expectedBytes,
                () -> "bytesKeyGenerator key length (" + bytesKeyGenerator.getKeyLength()
                        + " bytes) does not match " + encryptionMethod.getName()
                        + " (" + expectedBytes + " bytes)");
        this.encryptionMethod = encryptionMethod;
        this.bytesKeyGenerator = bytesKeyGenerator;
        this.keyUse = Objects.requireNonNull(keyUse, "keyUse must not be null");
    }

    @Override
    public String getAlgorithm() {
        return this.encryptionMethod.getName();
    }

    public EncryptionMethod getEncryptionMethod() {
        return this.encryptionMethod;
    }

    public int getKeyLength() {
        return this.bytesKeyGenerator.getKeyLength();
    }

    @Override
    public OctetSequenceKey generateKey(String kid) {
        Assert.hasText(kid, "kid must not be blank");
        byte[] keyBytes = this.bytesKeyGenerator.generateKey();
        Date iat = Date.from(Instant.now().truncatedTo(ChronoUnit.SECONDS));
        return new OctetSequenceKey.Builder(keyBytes)
                .keyID(kid)
                .algorithm(new Algorithm(this.encryptionMethod.getName()))
                .keyUse(this.keyUse)
                .issueTime(iat)
                .build();
    }

    @Override
    public OctetSequenceKey generateKey() {
        return generateKey(UUID.randomUUID().toString());
    }

    private static int requireKeyLengthBytes(EncryptionMethod encryptionMethod) {
        Objects.requireNonNull(encryptionMethod, "encryptionMethod must not be null");
        int bitLength = encryptionMethod.cekBitLength();
        Assert.isTrue(bitLength > 0 && bitLength % 8 == 0,
                () -> "Unsupported symmetric encryption method: " + encryptionMethod);
        return bitLength / 8;
    }
}

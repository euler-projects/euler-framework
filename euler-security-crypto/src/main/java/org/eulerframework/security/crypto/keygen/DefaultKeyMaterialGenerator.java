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
import org.eulerframework.security.crypto.encrypt.JweDataEncryptor;
import org.springframework.security.crypto.keygen.BytesKeyGenerator;
import org.springframework.security.crypto.keygen.KeyGenerators;
import org.springframework.util.Assert;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * Default {@link KeyMaterialGenerator} supporting all standard JWA symmetric
 * {@link EncryptionMethod}s out of the box ({@code A128GCM}, {@code A192GCM},
 * {@code A256GCM}, {@code A128CBC-HS256}, {@code A192CBC-HS384},
 * {@code A256CBC-HS512}), with constructor hooks to register custom keyed
 * algorithms.
 */
public final class DefaultKeyMaterialGenerator implements KeyMaterialGenerator {

    private final Map<String, BytesKeyGenerator> generatorsByAlg;

    public DefaultKeyMaterialGenerator() {
        this(buildDefaultGenerators());
    }

    public DefaultKeyMaterialGenerator(Map<String, BytesKeyGenerator> generatorsByAlg) {
        Assert.notNull(generatorsByAlg, "generatorsByAlg must not be null");
        Assert.notEmpty(generatorsByAlg, "generatorsByAlg must not be empty");
        Map<String, BytesKeyGenerator> normalized = new LinkedHashMap<>();
        for (Map.Entry<String, BytesKeyGenerator> entry : generatorsByAlg.entrySet()) {
            Assert.hasText(entry.getKey(), "algorithm identifier must not be blank");
            Objects.requireNonNull(entry.getValue(), "BytesKeyGenerator must not be null");
            normalized.put(entry.getKey().toUpperCase(Locale.ROOT), entry.getValue());
        }
        this.generatorsByAlg = Map.copyOf(normalized);
    }

    @Override
    public byte[] generateKeyMaterial(String alg) {
        Assert.hasText(alg, "alg must not be blank");
        String canonical = alg.toUpperCase(Locale.ROOT);
        BytesKeyGenerator generator = this.generatorsByAlg.get(canonical);
        if (generator == null) {
            throw new IllegalArgumentException("Unsupported key generation algorithm '"
                    + alg + "'; supported algorithms: " + this.generatorsByAlg.keySet());
        }
        return generator.generateKey();
    }

    private static Map<String, BytesKeyGenerator> buildDefaultGenerators() {
        Map<String, BytesKeyGenerator> defaults = new LinkedHashMap<>();
        for (EncryptionMethod method : JweDataEncryptor.SUPPORTED_ENCRYPTION_METHODS) {
            defaults.put(method.getName().toUpperCase(Locale.ROOT),
                    KeyGenerators.secureRandom(method.cekBitLength() / 8));
        }
        return defaults;
    }
}

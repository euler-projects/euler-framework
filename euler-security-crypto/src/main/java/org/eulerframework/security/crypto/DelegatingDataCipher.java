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
package org.eulerframework.security.crypto;

import com.nimbusds.jose.EncryptionMethod;
import com.nimbusds.jose.Header;
import com.nimbusds.jose.JWEAlgorithm;
import com.nimbusds.jose.JWEHeader;
import com.nimbusds.jose.util.Base64URL;
import org.eulerframework.security.jwk.JwkRepository;
import org.jspecify.annotations.Nullable;
import org.springframework.util.Assert;

import java.text.ParseException;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * Policy-driven dispatching {@link DataCipher} modelled after Spring Security's
 * {@code DelegatingPasswordEncoder}.
 *
 * <h2>Encryption</h2>
 * Queries {@link DataEncryptionPolicySource#getPolicy()} on each call:
 * <ul>
 *   <li>When {@link DataEncryptionSpec#enabled() enabled} is {@code false},
 *       delegates to {@link PlainDataCipher} ({@code "NONE"}), producing
 *       standard RFC 7515 Unsecured JOSE {@code PlainObject} strings.</li>
 *   <li>When {@code enabled} is {@code true}, dispatches to the registered
 *       {@link KeyedDataCipher} for {@link DataEncryptionSpec#alg() alg} and
 *       encrypts using {@link DataEncryptionSpec#kid() kid} (producing standard
 *       RFC 7516 JWE Compact strings via {@link JweDataCipher}).</li>
 * </ul>
 *
 * <h2>Decryption</h2>
 * Self-describing and completely independent of the current encryption policy:
 * <ol>
 *   <li><b>Standard dot-separated ({@code '.'}) JOSE Compact format</b>:
 *       peeks the Base64URL-encoded JOSE Header segment before the first
 *       {@code '.'}. Unsecured headers ({@code "alg": "none"}) dispatch to
 *       {@code "NONE"}; JWE Direct Encryption headers ({@code "alg": "dir",
 *       "enc": "<ENC>"}) dispatch by {@code <ENC>} (e.g. {@code "A256GCM"});
 *       key-wrapped JWE headers dispatch by {@code alg} (falling back to
 *       {@code enc}). Cryptographic authentication (GCM tag + Protected Header
 *       AAD) is enforced by the target {@link DataCipher}.</li>
 *   <li><b>Legacy colon-separated ({@code ':'}) v1 envelope format</b>:
 *       transparently falls back to {@link LegacyEnvelopeDecryptor} so existing
 *       {@code AES-256-GCM} and {@code noop} rows persisted prior to the JOSE
 *       migration continue to decrypt seamlessly using the same key material.</li>
 * </ol>
 */
public final class DelegatingDataCipher implements DataCipher {

    private final Map<String, DataCipher> ciphersByAlg;
    private final DataEncryptionPolicySource policySource;
    private final LegacyEnvelopeDecryptor legacyDecryptor;

    /**
     * Construct a {@code DelegatingDataCipher} backed by a static
     * {@link DataEncryptionSpec}.
     */
    public DelegatingDataCipher(DataEncryptionSpec staticPolicy, Map<String, DataCipher> ciphers) {
        this(staticPolicy, ciphers, null);
    }

    /**
     * Construct a {@code DelegatingDataCipher} backed by a static
     * {@link DataEncryptionSpec} and an optional legacy v1
     * {@link JwkRepository}.
     */
    public DelegatingDataCipher(DataEncryptionSpec staticPolicy,
                                Map<String, DataCipher> ciphers,
                                @Nullable JwkRepository legacyJwkRepository) {
        this(validateStaticPolicy(staticPolicy, ciphers), ciphers, legacyJwkRepository);
    }

    /**
     * Construct a {@code DelegatingDataCipher} backed by a dynamic
     * {@link DataEncryptionPolicySource}.
     */
    public DelegatingDataCipher(DataEncryptionPolicySource policySource, Map<String, DataCipher> ciphers) {
        this(policySource, ciphers, null);
    }

    /**
     * Construct a {@code DelegatingDataCipher} backed by a dynamic
     * {@link DataEncryptionPolicySource} and an optional legacy v1
     * {@link JwkRepository}.
     */
    public DelegatingDataCipher(DataEncryptionPolicySource policySource,
                                Map<String, DataCipher> ciphers,
                                @Nullable JwkRepository legacyJwkRepository) {
        this.policySource = Objects.requireNonNull(policySource, "policySource must not be null");
        Assert.notNull(ciphers, "ciphers must not be null");
        Assert.notEmpty(ciphers, "ciphers must not be empty");
        Map<String, DataCipher> normalized = new LinkedHashMap<>();
        for (Map.Entry<String, DataCipher> e : ciphers.entrySet()) {
            Assert.hasText(e.getKey(), "cipher algorithm id must not be blank");
            Objects.requireNonNull(e.getValue(), "cipher must not be null");
            String key = normalize(e.getKey());
            if (normalized.containsKey(key)) {
                throw new IllegalStateException("Duplicate cipher registration for alg '" + e.getKey() + "'");
            }
            normalized.put(key, e.getValue());
        }
        this.ciphersByAlg = Map.copyOf(normalized);
        this.legacyDecryptor = new LegacyEnvelopeDecryptor(legacyJwkRepository);
    }

    @Override
    public String encrypt(String plaintext) {
        Assert.notNull(plaintext, "plaintext must not be null");
        DataEncryptionSpec spec = Objects.requireNonNull(
                this.policySource.getPolicy(), "policySource returned null DataEncryptionSpec");
        if (!spec.enabled()) {
            DataCipher plain = this.ciphersByAlg.get(normalize(PlainDataCipher.ALGORITHM));
            if (plain == null) {
                throw new IllegalStateException("Data encryption is disabled, but no '"
                        + PlainDataCipher.ALGORITHM + "' DataCipher is registered; known algorithms: "
                        + this.ciphersByAlg.keySet());
            }
            return plain.encrypt(plaintext);
        }

        String alg = Objects.requireNonNull(spec.alg());
        String kid = Objects.requireNonNull(spec.kid());
        DataCipher delegate = this.ciphersByAlg.get(normalize(alg));
        if (delegate == null) {
            throw new IllegalStateException("No DataCipher registered for algorithm '"
                    + alg + "'; known algorithms: " + this.ciphersByAlg.keySet());
        }
        if (delegate instanceof KeyedDataCipher keyedDelegate) {
            return keyedDelegate.encrypt(plaintext, kid);
        }
        throw new IllegalStateException("DataCipher registered for algorithm '" + alg
                + "' does not implement KeyedDataCipher and cannot encrypt with kid '" + kid + "'");
    }

    @Override
    public String decrypt(String ciphertext) {
        Assert.notNull(ciphertext, "ciphertext must not be null");
        int dotIdx = ciphertext.indexOf('.');
        int colonIdx = ciphertext.indexOf(':');

        if (dotIdx > 0 && (colonIdx < 0 || dotIdx < colonIdx)) {
            String targetAlg = resolveJoseDelegateKey(ciphertext.substring(0, dotIdx));
            DataCipher delegate = this.ciphersByAlg.get(normalize(targetAlg));
            if (delegate == null) {
                throw new IllegalStateException("No DataCipher registered for JOSE algorithm '"
                        + targetAlg + "'; known algorithms: " + this.ciphersByAlg.keySet());
            }
            return delegate.decrypt(ciphertext);
        }

        if (colonIdx > 0) {
            return this.legacyDecryptor.decrypt(ciphertext);
        }

        throw new IllegalArgumentException(
                "Malformed ciphertext: expected JOSE compact serialization ('.') or legacy v1 envelope (':')");
    }

    /** Returns the current {@link DataEncryptionSpec} snapshot from the configured policy source. */
    public DataEncryptionSpec currentPolicy() {
        return this.policySource.getPolicy();
    }

    private String resolveJoseDelegateKey(String encodedHeaderSegment) {
        Header header;
        try {
            header = Header.parse(new Base64URL(encodedHeaderSegment));
        }
        catch (ParseException ex) {
            throw new IllegalArgumentException("Malformed JOSE header segment", ex);
        }

        if (header instanceof JWEHeader jweHeader) {
            if (JWEAlgorithm.DIR.equals(jweHeader.getAlgorithm())) {
                EncryptionMethod enc = jweHeader.getEncryptionMethod();
                if (enc == null) {
                    throw new IllegalArgumentException("JWE header missing 'enc'");
                }
                return enc.getName();
            }
            String algName = jweHeader.getAlgorithm().getName();
            if (this.ciphersByAlg.containsKey(normalize(algName))) {
                return algName;
            }
            EncryptionMethod enc = jweHeader.getEncryptionMethod();
            if (enc != null) {
                return enc.getName();
            }
            return algName;
        }

        return header.getAlgorithm().getName();
    }

    private static DataEncryptionPolicySource validateStaticPolicy(
            DataEncryptionSpec staticPolicy, Map<String, DataCipher> ciphers) {
        Objects.requireNonNull(staticPolicy, "staticPolicy must not be null");
        Assert.notNull(ciphers, "ciphers must not be null");
        String targetKey = staticPolicy.enabled()
                ? normalize(Objects.requireNonNull(staticPolicy.alg()))
                : normalize(PlainDataCipher.ALGORITHM);
        boolean found = ciphers.keySet().stream()
                .filter(Objects::nonNull)
                .anyMatch(k -> normalize(k).equals(targetKey));
        if (!found) {
            throw new IllegalStateException("Algorithm '" + targetKey
                    + "' required by staticPolicy is not registered; known algorithms: " + ciphers.keySet());
        }
        if (staticPolicy.enabled()) {
            DataCipher target = ciphers.entrySet().stream()
                    .filter(e -> e.getKey() != null && normalize(e.getKey()).equals(targetKey))
                    .map(Map.Entry::getValue)
                    .findFirst()
                    .orElse(null);
            if (!(target instanceof KeyedDataCipher)) {
                throw new IllegalStateException("DataCipher registered for algorithm '" + targetKey
                        + "' does not implement KeyedDataCipher");
            }
        }
        return () -> staticPolicy;
    }

    private static String normalize(String alg) {
        return alg.toUpperCase(Locale.ROOT);
    }
}

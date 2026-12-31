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
package org.eulerframework.security.crypto.encrypt;

import com.nimbusds.jose.EncryptionMethod;
import com.nimbusds.jose.Header;
import com.nimbusds.jose.JWEAlgorithm;
import com.nimbusds.jose.JWEHeader;
import com.nimbusds.jose.util.Base64URL;
import org.eulerframework.security.crypto.policy.DataEncryptionPolicy;
import org.eulerframework.security.crypto.policy.DataEncryptionPolicySource;
import org.eulerframework.security.jwk.JwkRepository;
import org.jspecify.annotations.Nullable;
import org.springframework.security.crypto.encrypt.TextEncryptor;
import org.springframework.util.Assert;

import java.text.ParseException;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * Policy-driven dispatching {@link TextEncryptor} modelled after Spring
 * Security's {@code DelegatingPasswordEncoder}.
 *
 * <h2>Encryption</h2>
 * Queries {@link DataEncryptionPolicySource#getPolicy()} on each call:
 * <ul>
 *   <li>When {@link DataEncryptionPolicy#enabled() enabled} is {@code false},
 *       delegates to {@link PlainJoseTextEncryptor} ({@code "NONE"}), producing
 *       standard RFC 7515 Unsecured JOSE {@code PlainObject} strings.</li>
 *   <li>When {@code enabled} is {@code true}, dispatches to the registered
 *       {@link KeyedTextEncryptor} for {@link DataEncryptionPolicy#alg() alg}
 *       and encrypts using {@link DataEncryptionPolicy#kid() kid} (producing
 *       standard RFC 7516 JWE Compact strings via {@link JweTextEncryptor}).</li>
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
 *       AAD) is enforced by the target {@link TextEncryptor}.</li>
 *   <li><b>Legacy colon-separated ({@code ':'}) v1 envelope format</b>:
 *       transparently falls back to {@link LegacyEnvelopeDecryptor} so existing
 *       {@code AES-256-GCM} and {@code noop} rows persisted prior to the JOSE
 *       migration continue to decrypt seamlessly using the same key material.</li>
 * </ol>
 */
public final class DelegatingTextEncryptor implements TextEncryptor {

    private final Map<String, TextEncryptor> encryptorsByAlg;
    private final DataEncryptionPolicySource policySource;
    private final LegacyEnvelopeDecryptor legacyDecryptor;

    /**
     * Construct a {@code DelegatingTextEncryptor} backed by a static
     * {@link DataEncryptionPolicy}.
     */
    public DelegatingTextEncryptor(DataEncryptionPolicy staticPolicy, Map<String, TextEncryptor> encryptors) {
        this(staticPolicy, encryptors, null);
    }

    /**
     * Construct a {@code DelegatingTextEncryptor} backed by a static
     * {@link DataEncryptionPolicy} and an optional legacy v1
     * {@link JwkRepository}.
     */
    public DelegatingTextEncryptor(DataEncryptionPolicy staticPolicy,
                                   Map<String, TextEncryptor> encryptors,
                                   @Nullable JwkRepository legacyJwkRepository) {
        this(validateStaticPolicy(staticPolicy, encryptors), encryptors, legacyJwkRepository);
    }

    /**
     * Construct a {@code DelegatingTextEncryptor} backed by a dynamic
     * {@link DataEncryptionPolicySource}.
     */
    public DelegatingTextEncryptor(DataEncryptionPolicySource policySource, Map<String, TextEncryptor> encryptors) {
        this(policySource, encryptors, null);
    }

    /**
     * Construct a {@code DelegatingTextEncryptor} backed by a dynamic
     * {@link DataEncryptionPolicySource} and an optional legacy v1
     * {@link JwkRepository}.
     */
    public DelegatingTextEncryptor(DataEncryptionPolicySource policySource,
                                   Map<String, TextEncryptor> encryptors,
                                   @Nullable JwkRepository legacyJwkRepository) {
        this.policySource = Objects.requireNonNull(policySource, "policySource must not be null");
        Assert.notNull(encryptors, "encryptors must not be null");
        Assert.notEmpty(encryptors, "encryptors must not be empty");
        Map<String, TextEncryptor> normalized = new LinkedHashMap<>();
        for (Map.Entry<String, TextEncryptor> e : encryptors.entrySet()) {
            Assert.hasText(e.getKey(), "encryptor algorithm id must not be blank");
            Objects.requireNonNull(e.getValue(), "encryptor must not be null");
            String key = normalize(e.getKey());
            if (normalized.containsKey(key)) {
                throw new IllegalStateException("Duplicate encryptor registration for alg '" + e.getKey() + "'");
            }
            normalized.put(key, e.getValue());
        }
        this.encryptorsByAlg = Map.copyOf(normalized);
        this.legacyDecryptor = new LegacyEnvelopeDecryptor(legacyJwkRepository);
    }

    @Override
    public String encrypt(String plaintext) {
        Assert.notNull(plaintext, "plaintext must not be null");
        DataEncryptionPolicy policy = Objects.requireNonNull(
                this.policySource.getPolicy(), "policySource returned null DataEncryptionPolicy");
        if (!policy.enabled()) {
            TextEncryptor plain = this.encryptorsByAlg.get(normalize(PlainJoseTextEncryptor.ALGORITHM));
            if (plain == null) {
                throw new IllegalStateException("Data encryption is disabled, but no '"
                        + PlainJoseTextEncryptor.ALGORITHM + "' TextEncryptor is registered; known algorithms: "
                        + this.encryptorsByAlg.keySet());
            }
            return plain.encrypt(plaintext);
        }

        String alg = Objects.requireNonNull(policy.alg());
        String kid = Objects.requireNonNull(policy.kid());
        TextEncryptor delegate = this.encryptorsByAlg.get(normalize(alg));
        if (delegate == null) {
            throw new IllegalStateException("No TextEncryptor registered for algorithm '"
                    + alg + "'; known algorithms: " + this.encryptorsByAlg.keySet());
        }
        if (delegate instanceof KeyedTextEncryptor keyedDelegate) {
            return keyedDelegate.encrypt(plaintext, kid);
        }
        throw new IllegalStateException("TextEncryptor registered for algorithm '" + alg
                + "' does not implement KeyedTextEncryptor and cannot encrypt with kid '" + kid + "'");
    }

    @Override
    public String decrypt(String ciphertext) {
        Assert.notNull(ciphertext, "ciphertext must not be null");
        int dotIdx = ciphertext.indexOf('.');
        int colonIdx = ciphertext.indexOf(':');

        if (dotIdx > 0 && (colonIdx < 0 || dotIdx < colonIdx)) {
            String targetAlg = resolveJoseDelegateKey(ciphertext.substring(0, dotIdx));
            TextEncryptor delegate = this.encryptorsByAlg.get(normalize(targetAlg));
            if (delegate == null) {
                throw new IllegalStateException("No TextEncryptor registered for JOSE algorithm '"
                        + targetAlg + "'; known algorithms: " + this.encryptorsByAlg.keySet());
            }
            return delegate.decrypt(ciphertext);
        }

        if (colonIdx > 0) {
            return this.legacyDecryptor.decrypt(ciphertext);
        }

        throw new IllegalArgumentException(
                "Malformed ciphertext: expected JOSE compact serialization ('.') or legacy v1 envelope (':')");
    }

    /** Returns the current {@link DataEncryptionPolicy} snapshot from the configured policy source. */
    public DataEncryptionPolicy currentPolicy() {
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
            if (this.encryptorsByAlg.containsKey(normalize(algName))) {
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
            DataEncryptionPolicy staticPolicy, Map<String, TextEncryptor> encryptors) {
        Objects.requireNonNull(staticPolicy, "staticPolicy must not be null");
        Assert.notNull(encryptors, "encryptors must not be null");
        String targetKey = staticPolicy.enabled()
                ? normalize(Objects.requireNonNull(staticPolicy.alg()))
                : normalize(PlainJoseTextEncryptor.ALGORITHM);
        boolean found = encryptors.keySet().stream()
                .anyMatch(k -> normalize(k).equals(targetKey));
        if (!found) {
            throw new IllegalStateException("Algorithm '" + targetKey
                    + "' required by staticPolicy is not registered; known algorithms: " + encryptors.keySet());
        }
        if (staticPolicy.enabled()) {
            TextEncryptor target = encryptors.entrySet().stream()
                    .filter(e -> e.getKey() != null && normalize(e.getKey()).equals(targetKey))
                    .map(Map.Entry::getValue)
                    .findFirst()
                    .orElse(null);
            if (!(target instanceof KeyedTextEncryptor)) {
                throw new IllegalStateException("TextEncryptor registered for algorithm '" + targetKey
                        + "' does not implement KeyedTextEncryptor");
            }
        }
        return () -> staticPolicy;
    }

    private static String normalize(String alg) {
        return alg.toUpperCase(Locale.ROOT);
    }
}

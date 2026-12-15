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

import org.jspecify.annotations.Nullable;
import org.springframework.security.crypto.encrypt.TextEncryptor;
import org.springframework.util.Assert;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Adapter that wraps one or more Spring Security {@link TextEncryptor}
 * instances (such as {@code Encryptors.delux(password, salt)} or a Spring
 * Vault Transit {@code TextEncryptor}) into an envelope-framing
 * {@link DataCipher}.
 *
 * <p>The inner {@link TextEncryptor} output is UTF-8 encoded into a single
 * Base64URL body segment of an {@link EncryptedEnvelopeCodec envelope}, so
 * arbitrary inner ciphertext formats (including colon-separated prefixes such
 * as {@code vault:v1:...}) round-trip losslessly and participate cleanly in
 * {@link DelegatingDataCipher} dispatch and multi-key rotation.
 */
public final class TextEncryptorDataCipher implements DataCipher {

    private final String algorithmId;
    private final @Nullable String primaryKid;
    private final @Nullable TextEncryptor keylessEncryptor;
    private final Map<String, TextEncryptor> encryptorsByKid;

    /**
     * Wraps a single keyless {@link TextEncryptor} (e.g. an externally-versioned
     * Vault {@code TextEncryptor}); envelopes omit the {@code kid} header field.
     */
    public TextEncryptorDataCipher(String algorithmId, TextEncryptor encryptor) {
        Assert.hasText(algorithmId, "algorithmId must not be blank");
        this.algorithmId = algorithmId;
        this.primaryKid = null;
        this.keylessEncryptor = Objects.requireNonNull(encryptor, "encryptor must not be null");
        this.encryptorsByKid = Map.of();
    }

    /**
     * Wraps a single keyed {@link TextEncryptor}; envelopes stamp {@code kid}
     * in the header and require the same {@code kid} on decrypt.
     */
    public TextEncryptorDataCipher(String algorithmId, String kid, TextEncryptor encryptor) {
        this(algorithmId, kid, Map.of(
                requireNonBlank(kid, "kid must not be blank"),
                Objects.requireNonNull(encryptor, "encryptor must not be null")));
    }

    /**
     * Wraps a map of {@code kid -> TextEncryptor} for multi-key rotation.
     * New ciphertexts are encrypted with {@code primaryKid}; historical
     * ciphertexts are decrypted using the {@link TextEncryptor} matching the
     * envelope's {@code kid}.
     */
    public TextEncryptorDataCipher(String algorithmId,
                                   String primaryKid,
                                   Map<String, TextEncryptor> encryptorsByKid) {
        Assert.hasText(algorithmId, "algorithmId must not be blank");
        Assert.hasText(primaryKid, "primaryKid must not be blank");
        Assert.notNull(encryptorsByKid, "encryptorsByKid must not be null");
        Assert.notEmpty(encryptorsByKid, "encryptorsByKid must not be empty");
        Map<String, TextEncryptor> copy = new LinkedHashMap<>();
        for (Map.Entry<String, TextEncryptor> entry : encryptorsByKid.entrySet()) {
            Assert.hasText(entry.getKey(), "kid must not be blank");
            Objects.requireNonNull(entry.getValue(), "TextEncryptor must not be null");
            copy.put(entry.getKey(), entry.getValue());
        }
        if (!copy.containsKey(primaryKid)) {
            throw new IllegalStateException("primaryKid '" + primaryKid
                    + "' does not match any registered kid; known kids: " + copy.keySet());
        }
        this.algorithmId = algorithmId;
        this.primaryKid = primaryKid;
        this.keylessEncryptor = null;
        this.encryptorsByKid = Map.copyOf(copy);
    }

    @Override
    public String encrypt(String plaintext) {
        Assert.notNull(plaintext, "plaintext must not be null");
        TextEncryptor encryptor = this.keylessEncryptor != null
                ? this.keylessEncryptor
                : Objects.requireNonNull(this.encryptorsByKid.get(this.primaryKid));
        String innerCiphertext = Objects.requireNonNull(
                encryptor.encrypt(plaintext), "TextEncryptor returned null ciphertext");
        return EncryptedEnvelopeCodec.encode(
                this.algorithmId,
                this.primaryKid,
                EncryptedEnvelopeCodec.toUtf8(innerCiphertext));
    }

    @Override
    public String decrypt(String ciphertext) {
        Assert.notNull(ciphertext, "ciphertext must not be null");
        EncryptedEnvelopeCodec.Envelope envelope = EncryptedEnvelopeCodec.decode(ciphertext);
        if (!this.algorithmId.equalsIgnoreCase(envelope.algorithmId())) {
            throw new IllegalStateException("TextEncryptorDataCipher (" + this.algorithmId
                    + ") received envelope with alg '" + envelope.algorithmId() + "'");
        }
        List<byte[]> bodyParts = envelope.bodyParts();
        if (bodyParts.size() != 1) {
            throw new IllegalStateException("TextEncryptorDataCipher (" + this.algorithmId
                    + ") expects 1 body part, got " + bodyParts.size());
        }
        TextEncryptor encryptor = resolveDecryptor(envelope.kid());
        String innerCiphertext = EncryptedEnvelopeCodec.fromUtf8(bodyParts.getFirst());
        return encryptor.decrypt(innerCiphertext);
    }

    private TextEncryptor resolveDecryptor(@Nullable String kid) {
        if (this.keylessEncryptor != null) {
            if (kid != null) {
                throw new IllegalStateException("TextEncryptorDataCipher (" + this.algorithmId
                        + ") is configured without kid, but envelope carries kid '" + kid + "'");
            }
            return this.keylessEncryptor;
        }
        Assert.hasText(kid, () -> this.algorithmId + " envelope missing kid");
        TextEncryptor encryptor = this.encryptorsByKid.get(kid);
        if (encryptor == null) {
            throw new IllegalStateException("No TextEncryptor registered for algorithm '"
                    + this.algorithmId + "' with kid '" + kid + "'");
        }
        return encryptor;
    }

    private static String requireNonBlank(String value, String message) {
        Assert.hasText(value, message);
        return value;
    }
}

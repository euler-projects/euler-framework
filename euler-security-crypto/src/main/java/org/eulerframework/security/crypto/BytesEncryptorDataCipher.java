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
import org.springframework.security.crypto.encrypt.BytesEncryptor;
import org.springframework.util.Assert;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Adapter that wraps one or more Spring Security {@link BytesEncryptor}
 * instances (such as {@code Encryptors.stronger(password, salt)} or
 * {@code AesBytesEncryptor}) into an envelope-framing {@link DataCipher}.
 *
 * <p>Standard {@link BytesEncryptor} implementations produce raw
 * {@code byte[]} ciphertexts without algorithm or key-version metadata. This
 * adapter frames the encrypted bytes inside an {@link EncryptedEnvelopeCodec
 * envelope} carrying {@code alg} and an optional {@code kid}, allowing any
 * Spring {@link BytesEncryptor} to participate in {@link DelegatingDataCipher}
 * dispatch and multi-key rotation.
 */
public final class BytesEncryptorDataCipher implements DataCipher {

    private final String algorithmId;
    private final @Nullable String primaryKid;
    private final @Nullable BytesEncryptor keylessEncryptor;
    private final Map<String, BytesEncryptor> encryptorsByKid;

    /**
     * Wraps a single keyless {@link BytesEncryptor}; envelopes omit the
     * {@code kid} header field.
     */
    public BytesEncryptorDataCipher(String algorithmId, BytesEncryptor encryptor) {
        Assert.hasText(algorithmId, "algorithmId must not be blank");
        this.algorithmId = algorithmId;
        this.primaryKid = null;
        this.keylessEncryptor = Objects.requireNonNull(encryptor, "encryptor must not be null");
        this.encryptorsByKid = Map.of();
    }

    /**
     * Wraps a single keyed {@link BytesEncryptor}; envelopes stamp {@code kid}
     * in the header and require the same {@code kid} on decrypt.
     */
    public BytesEncryptorDataCipher(String algorithmId, String kid, BytesEncryptor encryptor) {
        this(algorithmId, kid, Map.of(
                requireNonBlank(kid, "kid must not be blank"),
                Objects.requireNonNull(encryptor, "encryptor must not be null")));
    }

    /**
     * Wraps a map of {@code kid -> BytesEncryptor} for multi-key rotation.
     * New ciphertexts are encrypted with {@code primaryKid}; historical
     * ciphertexts are decrypted using the {@link BytesEncryptor} matching the
     * envelope's {@code kid}.
     */
    public BytesEncryptorDataCipher(String algorithmId,
                                    String primaryKid,
                                    Map<String, BytesEncryptor> encryptorsByKid) {
        Assert.hasText(algorithmId, "algorithmId must not be blank");
        Assert.hasText(primaryKid, "primaryKid must not be blank");
        Assert.notNull(encryptorsByKid, "encryptorsByKid must not be null");
        Assert.notEmpty(encryptorsByKid, "encryptorsByKid must not be empty");
        Map<String, BytesEncryptor> copy = new LinkedHashMap<>();
        for (Map.Entry<String, BytesEncryptor> entry : encryptorsByKid.entrySet()) {
            Assert.hasText(entry.getKey(), "kid must not be blank");
            Objects.requireNonNull(entry.getValue(), "BytesEncryptor must not be null");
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
        BytesEncryptor encryptor = this.keylessEncryptor != null
                ? this.keylessEncryptor
                : Objects.requireNonNull(this.encryptorsByKid.get(this.primaryKid));
        byte[] encrypted = encryptor.encrypt(EncryptedEnvelopeCodec.toUtf8(plaintext));
        return EncryptedEnvelopeCodec.encode(this.algorithmId, this.primaryKid, encrypted);
    }

    @Override
    public String decrypt(String ciphertext) {
        Assert.notNull(ciphertext, "ciphertext must not be null");
        EncryptedEnvelopeCodec.Envelope envelope = EncryptedEnvelopeCodec.decode(ciphertext);
        if (!this.algorithmId.equalsIgnoreCase(envelope.algorithmId())) {
            throw new IllegalStateException("BytesEncryptorDataCipher (" + this.algorithmId
                    + ") received envelope with alg '" + envelope.algorithmId() + "'");
        }
        List<byte[]> bodyParts = envelope.bodyParts();
        if (bodyParts.size() != 1) {
            throw new IllegalStateException("BytesEncryptorDataCipher (" + this.algorithmId
                    + ") expects 1 body part, got " + bodyParts.size());
        }
        BytesEncryptor encryptor = resolveDecryptor(envelope.kid());
        byte[] decrypted = encryptor.decrypt(bodyParts.getFirst());
        return EncryptedEnvelopeCodec.fromUtf8(decrypted);
    }

    private BytesEncryptor resolveDecryptor(@Nullable String kid) {
        if (this.keylessEncryptor != null) {
            if (kid != null) {
                throw new IllegalStateException("BytesEncryptorDataCipher (" + this.algorithmId
                        + ") is configured without kid, but envelope carries kid '" + kid + "'");
            }
            return this.keylessEncryptor;
        }
        Assert.hasText(kid, () -> this.algorithmId + " envelope missing kid");
        BytesEncryptor encryptor = this.encryptorsByKid.get(kid);
        if (encryptor == null) {
            throw new IllegalStateException("No BytesEncryptor registered for algorithm '"
                    + this.algorithmId + "' with kid '" + kid + "'");
        }
        return encryptor;
    }

    private static String requireNonBlank(String value, String message) {
        Assert.hasText(value, message);
        return value;
    }
}

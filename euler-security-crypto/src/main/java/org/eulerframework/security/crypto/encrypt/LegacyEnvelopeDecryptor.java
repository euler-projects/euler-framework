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
import com.nimbusds.jose.util.JSONObjectUtils;
import org.eulerframework.security.jwk.JwkEntry;
import org.eulerframework.security.jwk.JwkRepository;
import org.jspecify.annotations.Nullable;
import org.springframework.util.Assert;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.text.ParseException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;

/**
 * Package-private backward-compatibility decoder and decryptor for historical
 * v1 colon-separated envelopes produced prior to the JOSE / JWE migration:
 * <ul>
 *   <li>{@code <b64url({"v":1,"alg":"AES-256-GCM","kid":"<kid>"})>:<b64url(iv)>:<b64url(ctWithTag)>}
 *       &mdash; decrypted using the 32-byte key identified by {@code <kid>}
 *       (registered under JWA {@code "A256GCM"}) with {@code AES/GCM/NoPadding}
 *       and empty AAD (matching legacy v1 semantics).</li>
 *   <li>{@code <b64url({"v":1,"alg":"noop"})>:<b64url(plaintext)>}
 *       &mdash; decoded directly as UTF-8 plaintext.</li>
 * </ul>
 *
 * <p>Read-only in production: new writes always emit standard JOSE
 * ({@link JweTextEncryptor} or {@link PlainJoseTextEncryptor}).
 */
final class LegacyEnvelopeDecryptor {

    static final int VERSION = 1;
    static final String LEGACY_AES_256_GCM = "AES-256-GCM";
    static final String LEGACY_NOOP = "noop";

    private static final String SEPARATOR = ":";
    private static final Base64.Decoder B64URL_DECODER = Base64.getUrlDecoder();
    private static final String CIPHER_TRANSFORMATION = "AES/GCM/NoPadding";
    private static final String KEY_ALGORITHM = "AES";
    private static final int IV_LENGTH = 12;
    private static final int TAG_LENGTH_BITS = 128;
    private static final int AES_256_KEY_LENGTH_BYTES = 32;

    record LegacyEnvelope(int version, String algorithmId, @Nullable String kid, List<byte[]> bodyParts) {
    }

    private final @Nullable JwkRepository jwkRepository;

    LegacyEnvelopeDecryptor(@Nullable JwkRepository jwkRepository) {
        this.jwkRepository = jwkRepository;
    }

    String decrypt(String legacyEnvelopeText) {
        LegacyEnvelope envelope = decode(legacyEnvelopeText);
        if (LEGACY_NOOP.equalsIgnoreCase(envelope.algorithmId())) {
            if (envelope.bodyParts().size() != 1) {
                throw new IllegalStateException("Legacy noop envelope expects 1 body part, got "
                        + envelope.bodyParts().size());
            }
            return new String(envelope.bodyParts().getFirst(), StandardCharsets.UTF_8);
        }
        if (LEGACY_AES_256_GCM.equalsIgnoreCase(envelope.algorithmId())) {
            if (this.jwkRepository == null) {
                throw new IllegalStateException(
                        "Cannot decrypt legacy AES-256-GCM envelope without a JwkRepository");
            }
            String kid = envelope.kid();
            Assert.hasText(kid, "Legacy AES-256-GCM envelope missing kid");
            if (envelope.bodyParts().size() != 2) {
                throw new IllegalStateException("Legacy AES-256-GCM envelope expects 2 body parts [iv, ctWithTag], got "
                        + envelope.bodyParts().size());
            }
            byte[] iv = envelope.bodyParts().get(0);
            byte[] ctWithTag = envelope.bodyParts().get(1);
            if (iv.length != IV_LENGTH) {
                throw new IllegalStateException("Legacy AES-256-GCM invalid IV length: expected "
                        + IV_LENGTH + ", got " + iv.length);
            }
            // The same 32-byte AES-256 key is now registered under standard JWA name "A256GCM"
            JwkEntry entry = this.jwkRepository.getJwk(EncryptionMethod.A256GCM.getName(), kid);
            byte[] material = entry.material();
            if (material.length != AES_256_KEY_LENGTH_BYTES) {
                throw new IllegalStateException("Legacy AES-256-GCM expects 32-byte key material, got "
                        + material.length + " (kid=" + kid + ")");
            }
            try {
                Cipher cipher = Cipher.getInstance(CIPHER_TRANSFORMATION);
                cipher.init(Cipher.DECRYPT_MODE,
                        new SecretKeySpec(material, KEY_ALGORITHM),
                        new GCMParameterSpec(TAG_LENGTH_BITS, iv));
                byte[] plaintext = cipher.doFinal(ctWithTag);
                return new String(plaintext, StandardCharsets.UTF_8);
            }
            catch (GeneralSecurityException ex) {
                throw new IllegalStateException("Legacy AES-256-GCM decryption failed (kid=" + kid + ")", ex);
            }
        }
        throw new IllegalStateException("Unsupported legacy v1 envelope algorithm '" + envelope.algorithmId() + "'");
    }

    static LegacyEnvelope decode(String envelope) {
        Assert.hasText(envelope, "envelope is required");
        String[] segments = envelope.split(SEPARATOR, -1);
        if (segments.length < 2) {
            throw new IllegalArgumentException(
                    "Malformed legacy envelope: expected at least 2 segments, got " + segments.length);
        }
        byte[] headerBytes;
        List<byte[]> bodyParts = new ArrayList<>(segments.length - 1);
        try {
            headerBytes = B64URL_DECODER.decode(segments[0]);
            for (int i = 1; i < segments.length; i++) {
                bodyParts.add(B64URL_DECODER.decode(segments[i]));
            }
        }
        catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("Malformed legacy envelope: invalid Base64URL content", ex);
        }

        Map<String, Object> header;
        try {
            header = JSONObjectUtils.parse(new String(headerBytes, StandardCharsets.UTF_8));
        }
        catch (ParseException ex) {
            throw new IllegalArgumentException("Malformed legacy envelope: header is not valid JSON", ex);
        }

        Object vObj = header.get("v");
        if (!(vObj instanceof Number vNum)) {
            throw new IllegalArgumentException("Malformed legacy envelope: header missing integer 'v'");
        }
        int version = vNum.intValue();
        if (version != VERSION) {
            throw new IllegalArgumentException("Unsupported legacy envelope version: " + version);
        }

        Object algObj = header.get("alg");
        if (!(algObj instanceof String alg) || alg.isEmpty()) {
            throw new IllegalArgumentException("Malformed legacy envelope: header missing 'alg'");
        }

        Object kidObj = header.get("kid");
        String kid = null;
        if (kidObj != null) {
            if (!(kidObj instanceof String kidStr) || kidStr.isEmpty()) {
                throw new IllegalArgumentException(
                        "Malformed legacy envelope: header field 'kid' must be a non-empty string when present");
            }
            kid = kidStr;
        }
        return new LegacyEnvelope(version, alg, kid, List.copyOf(bodyParts));
    }
}

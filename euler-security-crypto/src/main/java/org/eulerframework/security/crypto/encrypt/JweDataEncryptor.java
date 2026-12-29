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
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWEAlgorithm;
import com.nimbusds.jose.JWEHeader;
import com.nimbusds.jose.JWEObject;
import com.nimbusds.jose.Payload;
import com.nimbusds.jose.crypto.DirectDecrypter;
import com.nimbusds.jose.crypto.DirectEncrypter;
import org.eulerframework.security.jwk.JwkEntry;
import org.eulerframework.security.jwk.JwkRepository;
import org.jspecify.annotations.Nullable;
import org.springframework.util.Assert;
import org.springframework.util.StringUtils;

import java.nio.charset.StandardCharsets;
import java.text.ParseException;
import java.util.List;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * Standard RFC 7516 JWE Compact Serialization implementation of
 * {@link KeyedDataEncryptor} using RFC 7518 §4.5 Direct Encryption
 * ({@code "alg": "dir"}) with a symmetric JWA {@link EncryptionMethod}
 * (default {@link EncryptionMethod#A256GCM} / {@code "A256GCM"}).
 *
 * <p>Decoupled from key-level {@code primary} flags: callers either invoke
 * {@link #encrypt(String, String)} with an explicit {@code kid} (used by
 * {@link DelegatingDataEncryptor}) or construct a standalone instance with a
 * fixed {@code encryptionKid} / dynamic {@link Supplier} for dedicated
 * business scenarios.
 *
 * <p>Produces a 5-part dot-separated JWE Compact string:
 * <pre>{@code
 * BASE64URL(UTF8({"alg":"dir","enc":"A256GCM","kid":"<kid>"}))
 *   ..BASE64URL(IV).BASE64URL(Ciphertext).BASE64URL(AuthTag)
 * }</pre>
 * Per RFC 7516 §5.1, the Base64URL-encoded JWE Protected Header is authenticated
 * as AEAD Additional Authenticated Data (AAD), preventing header tampering.
 */
public final class JweDataEncryptor implements KeyedDataEncryptor {

    /** Default JWA content encryption algorithm ({@code "A256GCM"}). */
    public static final String DEFAULT_ALGORITHM = EncryptionMethod.A256GCM.getName();

    /** Standard JWA symmetric {@link EncryptionMethod}s supported by {@link DirectEncrypter}. */
    public static final List<EncryptionMethod> SUPPORTED_ENCRYPTION_METHODS = List.of(
            EncryptionMethod.A128GCM,
            EncryptionMethod.A192GCM,
            EncryptionMethod.A256GCM,
            EncryptionMethod.A128CBC_HS256,
            EncryptionMethod.A192CBC_HS384,
            EncryptionMethod.A256CBC_HS512
    );

    private final EncryptionMethod encryptionMethod;
    private final int expectedKeyLengthBytes;
    private final JwkRepository keys;
    private final @Nullable Supplier<String> encryptionKidSupplier;

    /**
     * Construct a {@code JweDataEncryptor} using {@link EncryptionMethod#A256GCM}
     * without a bound default {@code encryptionKid} (intended for registration
     * inside {@link DelegatingDataEncryptor}, which invokes
     * {@link #encrypt(String, String)}).
     */
    public JweDataEncryptor(JwkRepository keys) {
        this(EncryptionMethod.A256GCM, keys, (Supplier<String>) null);
    }

    /**
     * Construct a {@code JweDataEncryptor} for the given JWA
     * {@link EncryptionMethod} without a bound default {@code encryptionKid}
     * (intended for registration inside {@link DelegatingDataEncryptor}).
     */
    public JweDataEncryptor(EncryptionMethod encryptionMethod, JwkRepository keys) {
        this(encryptionMethod, keys, (Supplier<String>) null);
    }

    /**
     * Construct a standalone {@code JweDataEncryptor} using
     * {@link EncryptionMethod#A256GCM} bound to a fixed {@code encryptionKid}
     * for {@link #encrypt(String)}.
     */
    public JweDataEncryptor(JwkRepository keys, String encryptionKid) {
        this(EncryptionMethod.A256GCM, keys, encryptionKid);
    }

    /**
     * Construct a standalone {@code JweDataEncryptor} for the given JWA
     * {@link EncryptionMethod} bound to a fixed {@code encryptionKid} for
     * {@link #encrypt(String)}.
     */
    public JweDataEncryptor(EncryptionMethod encryptionMethod, JwkRepository keys, String encryptionKid) {
        this(encryptionMethod, keys, () -> encryptionKid);
        Assert.hasText(encryptionKid, "encryptionKid must not be blank");
    }

    /**
     * Construct a {@code JweDataEncryptor} for the given JWA
     * {@link EncryptionMethod} with an optional dynamic {@code encryptionKidSupplier}
     * consulted by {@link #encrypt(String)}.
     */
    public JweDataEncryptor(EncryptionMethod encryptionMethod,
                            JwkRepository keys,
                            @Nullable Supplier<String> encryptionKidSupplier) {
        this.encryptionMethod = Objects.requireNonNull(encryptionMethod, "encryptionMethod must not be null");
        this.keys = Objects.requireNonNull(keys, "keys must not be null");
        this.encryptionKidSupplier = encryptionKidSupplier;
        if (!DirectEncrypter.SUPPORTED_ENCRYPTION_METHODS.contains(encryptionMethod)
                || encryptionMethod.cekBitLength() <= 0) {
            throw new IllegalArgumentException("Unsupported JWE direct encryption method: " + encryptionMethod);
        }
        this.expectedKeyLengthBytes = encryptionMethod.cekBitLength() / 8;
    }

    public EncryptionMethod encryptionMethod() {
        return this.encryptionMethod;
    }

    @Override
    public String encrypt(String plaintext) {
        Assert.notNull(plaintext, "plaintext must not be null");
        if (this.encryptionKidSupplier == null) {
            throw new IllegalStateException("JweDataEncryptor (" + this.encryptionMethod.getName()
                    + ") has no default encryptionKid configured; supply an encryptionKid or call encrypt(plaintext, kid)");
        }
        String kid = this.encryptionKidSupplier.get();
        Assert.hasText(kid, "Resolved encryptionKid must not be blank");
        return encrypt(plaintext, kid);
    }

    @Override
    public String encrypt(String plaintext, String kid) {
        Assert.notNull(plaintext, "plaintext must not be null");
        Assert.hasText(kid, "kid must not be blank");
        JwkEntry entry = this.keys.getJwk(this.encryptionMethod.getName(), kid);
        if (!entry.isActive()) {
            throw new IllegalStateException("Key '" + kid + "' (algorithm '"
                    + entry.alg() + "') is " + entry.status() + " and cannot be used for new encryptions");
        }
        byte[] material = extractMaterial(entry);

        JWEHeader header = new JWEHeader.Builder(JWEAlgorithm.DIR, this.encryptionMethod)
                .keyID(entry.kid())
                .build();
        JWEObject jweObject = new JWEObject(header, new Payload(plaintext.getBytes(StandardCharsets.UTF_8)));
        try {
            jweObject.encrypt(new DirectEncrypter(material));
        }
        catch (JOSEException ex) {
            throw new IllegalStateException("JWE encryption failed (enc=" + this.encryptionMethod.getName()
                    + ", kid=" + entry.kid() + ")", ex);
        }
        return jweObject.serialize();
    }

    @Override
    public String decrypt(String ciphertext) {
        Assert.notNull(ciphertext, "ciphertext must not be null");
        JWEObject jweObject;
        try {
            jweObject = JWEObject.parse(ciphertext);
        }
        catch (ParseException ex) {
            throw new IllegalArgumentException("Malformed JWE compact ciphertext", ex);
        }

        JWEHeader header = jweObject.getHeader();
        if (!JWEAlgorithm.DIR.equals(header.getAlgorithm())) {
            throw new IllegalStateException("JweDataEncryptor (" + this.encryptionMethod.getName()
                    + ") expects JWE alg 'dir', got '" + header.getAlgorithm() + "'");
        }
        if (!this.encryptionMethod.equals(header.getEncryptionMethod())) {
            throw new IllegalStateException("JweDataEncryptor (" + this.encryptionMethod.getName()
                    + ") received JWE with enc '" + header.getEncryptionMethod() + "'");
        }
        String kid = header.getKeyID();
        if (!StringUtils.hasText(kid)) {
            throw new IllegalStateException("JWE header missing required 'kid'");
        }

        JwkEntry entry = this.keys.getJwk(this.encryptionMethod.getName(), kid);
        byte[] material = extractMaterial(entry);
        try {
            jweObject.decrypt(new DirectDecrypter(material));
        }
        catch (JOSEException ex) {
            throw new IllegalStateException("JWE decryption failed (enc=" + this.encryptionMethod.getName()
                    + ", kid=" + kid + ")", ex);
        }
        byte[] bytes = jweObject.getPayload().toBytes();
        return bytes == null ? "" : new String(bytes, StandardCharsets.UTF_8);
    }

    private byte[] extractMaterial(JwkEntry entry) {
        byte[] material = entry.material();
        if (material.length != this.expectedKeyLengthBytes) {
            throw new IllegalStateException("JWE enc '" + this.encryptionMethod.getName()
                    + "' expects " + this.expectedKeyLengthBytes + "-byte key material, got "
                    + material.length + " (kid=" + entry.kid() + ")");
        }
        return material;
    }
}

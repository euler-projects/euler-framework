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

import com.nimbusds.jose.Algorithm;
import com.nimbusds.jose.EncryptionMethod;
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWEAlgorithm;
import com.nimbusds.jose.JWEHeader;
import com.nimbusds.jose.JWEObject;
import com.nimbusds.jose.Payload;
import com.nimbusds.jose.crypto.DirectDecrypter;
import com.nimbusds.jose.crypto.DirectEncrypter;
import com.nimbusds.jose.jwk.OctetSequenceKey;
import org.springframework.util.Assert;
import org.springframework.util.StringUtils;

import java.text.ParseException;
import java.util.Locale;
import java.util.Objects;

/**
 * Standard RFC 7517 §7 ("Encrypted JWK") + RFC 7516 JWE implementation of
 * {@link KeyProtector}.
 *
 * <p>Represents each Data Encryption Key (DEK) as a standard RFC 7517 symmetric
 * JWK ({@link OctetSequenceKey}: {@code {"kty":"oct","alg":"<ALG>","kid":"<kid>","k":"..."}})
 * and encrypts that JWK JSON inside a JWE Compact Serialization envelope under
 * a 256-bit Master Key (KEK):
 * <pre>{@code
 * Header:  {"alg":"dir","enc":"A256GCM","kid":"<masterKid>","cty":"jwk+json"}
 * Payload: {"kty":"oct","alg":"A256GCM","kid":"<dekKid>","k":"<base64url(key)>"}
 * }</pre>
 *
 * <p>The outer JWE Protected Header remains 100% pure standard JOSE parameters
 * (zero custom header claims), while the AEAD-authenticated inner JWK binds
 * {@code (alg, kid)} so wrapped DEK rows cannot be transplanted across key
 * identifiers or algorithms in persistent storage.
 */
public final class JweKeyProtector implements KeyProtector {

    public static final String DEFAULT_MASTER_KID = "master";
    public static final String MASTER_KEY_ALGORITHM = EncryptionMethod.A256GCM.getName();
    public static final String CONTENT_TYPE_JWK_JSON = "jwk+json";

    private static final EncryptionMethod ENCRYPTION_METHOD = EncryptionMethod.A256GCM;
    private static final int KEY_LENGTH_BYTES = 32;

    private final KeyRepository masterKeys;

    /**
     * Convenience constructor for a single 32-byte master key identified as
     * {@link #DEFAULT_MASTER_KID}.
     */
    public JweKeyProtector(byte[] masterKeyMaterial) {
        this(DEFAULT_MASTER_KID, masterKeyMaterial);
    }

    /**
     * Convenience constructor for a single 32-byte master key with an explicit
     * {@code masterKid}.
     */
    public JweKeyProtector(String masterKid, byte[] masterKeyMaterial) {
        this(buildSingleMasterKeyRepository(masterKid, masterKeyMaterial));
    }

    /**
     * Full constructor accepting a {@link KeyRepository} of master keys
     * (registered under {@link #MASTER_KEY_ALGORITHM} / {@code "A256GCM"}),
     * enabling multi-KEK rotation.
     */
    public JweKeyProtector(KeyRepository masterKeys) {
        this.masterKeys = Objects.requireNonNull(masterKeys, "masterKeys must not be null");
    }

    @Override
    public String wrap(String alg, String kid, byte[] material) {
        Assert.hasText(alg, "alg must not be blank");
        Assert.hasText(kid, "kid must not be blank");
        Assert.notNull(material, "material must not be null");
        if (material.length == 0) {
            throw new IllegalArgumentException("material must not be empty");
        }

        KeyEntry master = this.masterKeys.getPrimaryKey(MASTER_KEY_ALGORITHM);
        assertMasterKeyLength(master);

        String canonicalDekAlg = alg.toUpperCase(Locale.ROOT);
        OctetSequenceKey dekJwk = new OctetSequenceKey.Builder(material)
                .algorithm(new Algorithm(canonicalDekAlg))
                .keyID(kid)
                .build();

        JWEHeader header = new JWEHeader.Builder(JWEAlgorithm.DIR, ENCRYPTION_METHOD)
                .keyID(master.kid())
                .contentType(CONTENT_TYPE_JWK_JSON)
                .build();

        JWEObject jweObject = new JWEObject(header, new Payload(dekJwk.toJSONString()));
        try {
            jweObject.encrypt(new DirectEncrypter(master.material()));
        }
        catch (JOSEException ex) {
            throw new IllegalStateException("Failed to wrap DEK (alg=" + canonicalDekAlg + ", kid=" + kid
                    + ") with master kid=" + master.kid(), ex);
        }
        return jweObject.serialize();
    }

    @Override
    public byte[] unwrap(String alg, String kid, String wrappedMaterial) {
        Assert.hasText(alg, "alg must not be blank");
        Assert.hasText(kid, "kid must not be blank");
        Assert.hasText(wrappedMaterial, "wrappedMaterial must not be blank");

        JWEObject jweObject;
        try {
            jweObject = JWEObject.parse(wrappedMaterial);
        }
        catch (ParseException ex) {
            throw new IllegalStateException("Malformed Encrypted JWK envelope (kid=" + kid + ")", ex);
        }

        JWEHeader header = jweObject.getHeader();
        if (!JWEAlgorithm.DIR.equals(header.getAlgorithm())
                || !ENCRYPTION_METHOD.equals(header.getEncryptionMethod())) {
            throw new IllegalStateException("Unexpected JWE header on wrapped DEK: alg="
                    + header.getAlgorithm() + ", enc=" + header.getEncryptionMethod());
        }
        if (!CONTENT_TYPE_JWK_JSON.equalsIgnoreCase(header.getContentType())) {
            throw new IllegalStateException("Unexpected JWE cty on wrapped DEK: expected '"
                    + CONTENT_TYPE_JWK_JSON + "', got '" + header.getContentType() + "'");
        }
        String masterKid = header.getKeyID();
        if (!StringUtils.hasText(masterKid)) {
            throw new IllegalStateException("Wrapped DEK JWE header missing master 'kid'");
        }

        String canonicalDekAlg = alg.toUpperCase(Locale.ROOT);
        KeyEntry master = this.masterKeys.getKey(MASTER_KEY_ALGORITHM, masterKid);
        assertMasterKeyLength(master);
        try {
            jweObject.decrypt(new DirectDecrypter(master.material()));
        }
        catch (JOSEException ex) {
            throw new IllegalStateException("Failed to unwrap DEK (alg=" + canonicalDekAlg + ", kid=" + kid
                    + ") with master kid=" + masterKid, ex);
        }

        OctetSequenceKey dekJwk;
        try {
            dekJwk = OctetSequenceKey.parse(jweObject.getPayload().toString());
        }
        catch (ParseException ex) {
            throw new IllegalStateException("Decrypted DEK payload is not a valid RFC 7517 symmetric JWK (kid="
                    + kid + ")", ex);
        }

        Algorithm jwkAlg = dekJwk.getAlgorithm();
        if (jwkAlg == null
                || !canonicalDekAlg.equalsIgnoreCase(jwkAlg.getName())
                || !kid.equals(dekJwk.getKeyID())) {
            throw new IllegalStateException("Failed to unwrap DEK: Encrypted JWK metadata mismatch "
                    + "(expected alg=" + canonicalDekAlg + ", kid=" + kid
                    + "; actual alg=" + jwkAlg + ", kid=" + dekJwk.getKeyID() + ")");
        }

        byte[] unwrapped = dekJwk.toByteArray();
        if (unwrapped.length == 0) {
            throw new IllegalStateException("Unwrapped DEK JWK material is empty (kid=" + kid + ")");
        }
        return unwrapped;
    }

    @Override
    public boolean needsRewrap(String wrappedMaterial) {
        Assert.hasText(wrappedMaterial, "wrappedMaterial must not be blank");
        JWEHeader header;
        try {
            header = JWEObject.parse(wrappedMaterial).getHeader();
        }
        catch (ParseException ex) {
            throw new IllegalArgumentException("Malformed Encrypted JWK envelope", ex);
        }
        KeyEntry primaryMaster = this.masterKeys.getPrimaryKey(MASTER_KEY_ALGORITHM);
        return !JWEAlgorithm.DIR.equals(header.getAlgorithm())
                || !ENCRYPTION_METHOD.equals(header.getEncryptionMethod())
                || !CONTENT_TYPE_JWK_JSON.equalsIgnoreCase(header.getContentType())
                || !primaryMaster.kid().equals(header.getKeyID());
    }

    private static void assertMasterKeyLength(KeyEntry master) {
        if (master.material().length != KEY_LENGTH_BYTES) {
            throw new IllegalStateException("Master key expects " + KEY_LENGTH_BYTES
                    + "-byte key material, got " + master.material().length
                    + " (masterKid=" + master.kid() + ")");
        }
    }

    private static KeyRepository buildSingleMasterKeyRepository(String masterKid, byte[] material) {
        Assert.hasText(masterKid, "masterKid must not be blank");
        Assert.notNull(material, "masterKeyMaterial must not be null");
        if (material.length != KEY_LENGTH_BYTES) {
            throw new IllegalArgumentException("Master key must be " + KEY_LENGTH_BYTES
                    + " bytes, got " + material.length);
        }
        return InMemoryKeyRepository.builder()
                .addKey(MASTER_KEY_ALGORITHM, masterKid, material)
                .primaryKid(MASTER_KEY_ALGORITHM, masterKid)
                .build();
    }
}

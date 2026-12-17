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
import com.nimbusds.jose.JOSEObject;
import com.nimbusds.jose.JWEAlgorithm;
import com.nimbusds.jose.JWEHeader;
import com.nimbusds.jose.JWEObject;
import com.nimbusds.jose.PlainObject;
import com.nimbusds.jose.crypto.DirectDecrypter;
import com.nimbusds.jose.util.Base64URL;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.security.crypto.encrypt.TextEncryptor;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DataCipherAndKeyRotationTest {

    @Test
    void jweDataCipherProducesStandardRfc7516JweSupportsKeyRotationAndAadProtection() throws Exception {
        byte[] keyV1 = KeyMaterialLoader.generateKey();
        byte[] keyV2 = KeyMaterialLoader.generateKey();

        KeyRepository repoV1 = InMemoryKeyRepository.builder()
                .addKey(JweDataCipher.DEFAULT_ALGORITHM, "k1", keyV1)
                .primaryKid(JweDataCipher.DEFAULT_ALGORITHM, "k1")
                .build();
        DataCipher cipherV1 = new JweDataCipher(repoV1);

        // Usable directly as Spring Security's TextEncryptor
        TextEncryptor asSpringTextEncryptor = cipherV1;
        String ctFromV1 = asSpringTextEncryptor.encrypt("sensitive-email@example.com");
        assertThat(ctFromV1).isNotEqualTo("sensitive-email@example.com");

        // Verify 100% standard RFC 7516 JWE Compact interoperability with raw Nimbus
        JWEObject parsedV1 = JWEObject.parse(ctFromV1);
        assertThat(parsedV1.getHeader().getAlgorithm()).isEqualTo(JWEAlgorithm.DIR);
        assertThat(parsedV1.getHeader().getEncryptionMethod()).isEqualTo(EncryptionMethod.A256GCM);
        assertThat(parsedV1.getHeader().getKeyID()).isEqualTo("k1");
        parsedV1.decrypt(new DirectDecrypter(keyV1));
        assertThat(parsedV1.getPayload().toString()).isEqualTo("sensitive-email@example.com");

        // Rotate primary to k2 while retaining k1 as ACTIVE for historical decryption
        KeyRepository repoV2 = InMemoryKeyRepository.builder()
                .addKey(JweDataCipher.DEFAULT_ALGORITHM, "k1", keyV1)
                .addKey(JweDataCipher.DEFAULT_ALGORITHM, "k2", keyV2)
                .primaryKid(JweDataCipher.DEFAULT_ALGORITHM, "k2")
                .build();
        DataCipher cipherV2 = new JweDataCipher(repoV2);

        assertThat(cipherV2.decrypt(ctFromV1)).isEqualTo("sensitive-email@example.com");

        String ctFromV2 = cipherV2.encrypt("new-secret");
        assertThat(JWEObject.parse(ctFromV2).getHeader().getKeyID()).isEqualTo("k2");
        assertThat(cipherV2.decrypt(ctFromV2)).isEqualTo("new-secret");

        // Protected Header AAD integrity: modifying kid in header segment fails GCM tag verification
        String[] jweParts = ctFromV1.split("\\.", -1);
        assertThat(jweParts).hasSize(5);
        Base64URL forgedHeader = new JWEHeader.Builder(JWEAlgorithm.DIR, EncryptionMethod.A256GCM)
                .keyID("k1")
                .customParam("tampered", true)
                .build()
                .toBase64URL();
        String tamperedJwe = forgedHeader + "." + jweParts[1] + "." + jweParts[2] + "." + jweParts[3] + "." + jweParts[4];
        assertThatThrownBy(() -> cipherV2.decrypt(tamperedJwe))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("JWE decryption failed");

        // Empty string is valid; null is rejected per TextEncryptor / @NullMarked contract
        assertThat(cipherV2.decrypt(cipherV2.encrypt(""))).isEmpty();
        assertThatThrownBy(() -> cipherV2.encrypt(null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> cipherV2.decrypt(null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void plainDataCipherProducesStandardRfc7515PlainObject() throws Exception {
        PlainDataCipher plain = new PlainDataCipher();
        String serialized = plain.encrypt("unencrypted-dev-value");

        JOSEObject jose = JOSEObject.parse(serialized);
        assertThat(jose).isInstanceOf(PlainObject.class);
        assertThat(jose.getHeader().getAlgorithm()).isEqualTo(Algorithm.NONE);
        assertThat(plain.decrypt(serialized)).isEqualTo("unencrypted-dev-value");

        // Empty string round-trip
        assertThat(plain.decrypt(plain.encrypt(""))).isEmpty();
        assertThatThrownBy(() -> plain.encrypt(null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> plain.decrypt(null)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void delegatingDataCipherRoutesAcrossJoseMethodsAndSeamlesslyDecryptsLegacyV1Envelopes() throws Exception {
        byte[] sharedAes256Key = KeyMaterialLoader.generateKey(32);
        byte[] aes128Key = KeyMaterialLoader.generateKey(16);
        byte[] cbcHs512Key = KeyMaterialLoader.generateKey(64);

        // "euler-00" is registered under standard JWA "A256GCM" with the existing 32-byte key file material
        KeyRepository keys = InMemoryKeyRepository.builder()
                .addKey("A256GCM", "euler-00", sharedAes256Key, KeyStatus.ACTIVE, true)
                .addKey("A128GCM", "aes128-01", aes128Key, KeyStatus.ACTIVE, true)
                .addKey("A256CBC-HS512", "cbc512-01", cbcHs512Key, KeyStatus.ACTIVE, true)
                .build();

        PlainDataCipher plain = new PlainDataCipher();
        JweDataCipher a256gcm = new JweDataCipher(EncryptionMethod.A256GCM, keys);
        JweDataCipher a128gcm = new JweDataCipher(EncryptionMethod.A128GCM, keys);
        JweDataCipher a256cbcHs512 = new JweDataCipher(EncryptionMethod.A256CBC_HS512, keys);

        DelegatingDataCipher delegating = new DelegatingDataCipher(
                "A256GCM",
                Map.of(
                        PlainDataCipher.ALGORITHM, plain,
                        "A256GCM", a256gcm,
                        "A128GCM", a128gcm,
                        "A256CBC-HS512", a256cbcHs512
                ),
                keys);

        // 1. Standard JOSE formats (PlainObject + multiple JWA EncryptionMethods)
        String plainJose = plain.encrypt("from-plain-none");
        String a128Jose = a128gcm.encrypt("from-a128gcm");
        String cbcJose = a256cbcHs512.encrypt("from-a256cbc-hs512");
        String primaryJose = delegating.encrypt("fresh-a256gcm-write");

        assertThat(JWEObject.parse(primaryJose).getHeader().getEncryptionMethod())
                .isEqualTo(EncryptionMethod.A256GCM);
        assertThat(delegating.decrypt(plainJose)).isEqualTo("from-plain-none");
        assertThat(delegating.decrypt(a128Jose)).isEqualTo("from-a128gcm");
        assertThat(delegating.decrypt(cbcJose)).isEqualTo("from-a256cbc-hs512");
        assertThat(delegating.decrypt(primaryJose)).isEqualTo("fresh-a256gcm-write");

        // 2. Historical v1 colon-separated envelopes (legacy AES-256-GCM without AAD + legacy noop)
        String legacyAesEnvelope = buildHistoricalV1AesGcmEnvelope("euler-00", sharedAes256Key, "+8613800138000");
        String legacyNoopEnvelope = buildHistoricalV1NoopEnvelope("legacy-noop-value");

        assertThat(delegating.decrypt(legacyAesEnvelope)).isEqualTo("+8613800138000");
        assertThat(delegating.decrypt(legacyNoopEnvelope)).isEqualTo("legacy-noop-value");

        assertThatThrownBy(() -> delegating.encrypt(null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> delegating.decrypt(null)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void keyMaterialLoaderLoadsStrictKeyFileAndSupportsMultiLengthDerivation(@TempDir Path tempDir) throws IOException {
        byte[] generated = KeyMaterialLoader.generateKey();
        assertThat(generated).hasSize(32);

        Path keyFile = tempDir.resolve("aes.key");
        Files.write(keyFile, generated);

        PosixFileAttributeView posix = Files.getFileAttributeView(keyFile, PosixFileAttributeView.class);
        if (posix != null) {
            Files.setPosixFilePermissions(keyFile, PosixFilePermissions.fromString("rw-r--r--"));
            assertThatThrownBy(() -> KeyMaterialLoader.loadFromKeyFile(keyFile))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("0600");

            Files.setPosixFilePermissions(keyFile, PosixFilePermissions.fromString("rw-------"));
        }

        byte[] loaded = KeyMaterialLoader.loadFromKeyFile(keyFile);
        assertThat(loaded).containsExactly(generated);

        // Verify JWA key length resolution for A128GCM (16B) and A256CBC-HS512 (64B)
        assertThat(KeyMaterialLoader.load("A128GCM", "k16", null, Map.of("passphrase", "dev"))).hasSize(16);
        assertThat(KeyMaterialLoader.load("A256CBC-HS512", "k64", null, Map.of("passphrase", "dev"))).hasSize(64);
    }

    /**
     * Produces the exact on-disk byte-for-byte v1 envelope emitted by the
     * pre-JOSE {@code AesGcmDataCipher} + {@code EncryptedEnvelopeCodec}.
     */
    private static String buildHistoricalV1AesGcmEnvelope(String kid, byte[] key32, String plaintext) throws Exception {
        Base64.Encoder b64u = Base64.getUrlEncoder().withoutPadding();
        byte[] iv = new byte[12];
        new SecureRandom().nextBytes(iv);

        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key32, "AES"), new GCMParameterSpec(128, iv));
        byte[] ctWithTag = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));

        String headerJson = "{\"v\":1,\"alg\":\"AES-256-GCM\",\"kid\":\"" + kid + "\"}";
        return b64u.encodeToString(headerJson.getBytes(StandardCharsets.UTF_8))
                + ":" + b64u.encodeToString(iv)
                + ":" + b64u.encodeToString(ctWithTag);
    }

    private static String buildHistoricalV1NoopEnvelope(String plaintext) {
        Base64.Encoder b64u = Base64.getUrlEncoder().withoutPadding();
        String headerJson = "{\"v\":1,\"alg\":\"noop\"}";
        return b64u.encodeToString(headerJson.getBytes(StandardCharsets.UTF_8))
                + ":" + b64u.encodeToString(plaintext.getBytes(StandardCharsets.UTF_8));
    }
}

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

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.security.crypto.encrypt.BytesEncryptor;
import org.springframework.security.crypto.encrypt.Encryptors;
import org.springframework.security.crypto.encrypt.TextEncryptor;
import org.springframework.security.crypto.keygen.KeyGenerators;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DataCipherAndKeyRotationTest {

    @Test
    void aesGcmKeyRotationAndSpringTextEncryptorInteroperability() {
        byte[] keyV1 = KeyMaterialLoader.generateKey();
        byte[] keyV2 = KeyMaterialLoader.generateKey();

        KeyRepository repoV1 = InMemoryKeyRepository.builder()
                .addKey(AesGcmDataCipher.ALGORITHM, "k1", keyV1)
                .primaryKid(AesGcmDataCipher.ALGORITHM, "k1")
                .build();
        DataCipher cipherV1 = new AesGcmDataCipher(repoV1);

        // Usable directly as Spring Security's TextEncryptor
        TextEncryptor asSpringTextEncryptor = cipherV1;
        String ctFromV1 = asSpringTextEncryptor.encrypt("sensitive-email@example.com");
        assertThat(ctFromV1).isNotEqualTo("sensitive-email@example.com");
        assertThat(EncryptedEnvelopeCodec.decode(ctFromV1).kid()).isEqualTo("k1");

        // Rotate primary to k2 while retaining k1 for historical decryption
        KeyRepository repoV2 = InMemoryKeyRepository.builder()
                .addKey(AesGcmDataCipher.ALGORITHM, "k1", keyV1)
                .addKey(AesGcmDataCipher.ALGORITHM, "k2", keyV2)
                .primaryKid(AesGcmDataCipher.ALGORITHM, "k2")
                .build();
        DataCipher cipherV2 = new AesGcmDataCipher(repoV2);

        assertThat(cipherV2.decrypt(ctFromV1)).isEqualTo("sensitive-email@example.com");

        String ctFromV2 = cipherV2.encrypt("new-secret");
        assertThat(EncryptedEnvelopeCodec.decode(ctFromV2).kid()).isEqualTo("k2");
        assertThat(cipherV2.decrypt(ctFromV2)).isEqualTo("new-secret");

        // Empty string is valid; null is rejected per TextEncryptor / @NullMarked contract
        assertThat(cipherV2.decrypt(cipherV2.encrypt(""))).isEmpty();
        assertThatThrownBy(() -> cipherV2.encrypt(null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> cipherV2.decrypt(null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void bytesEncryptorDataCipherSupportsSpringStrongerEncryptorAndKeyRotation() {
        BytesEncryptor encV1 = Encryptors.stronger("pass-1", KeyGenerators.string().generateKey());
        BytesEncryptor encV2 = Encryptors.stronger("pass-2", KeyGenerators.string().generateKey());

        DataCipher phase1 = new BytesEncryptorDataCipher("PBKDF2-AES-GCM", "v1", encV1);
        String oldCiphertext = phase1.encrypt("legacy-payload");

        DataCipher phase2 = new BytesEncryptorDataCipher(
                "PBKDF2-AES-GCM",
                "v2",
                Map.of("v1", encV1, "v2", encV2));

        assertThat(phase2.decrypt(oldCiphertext)).isEqualTo("legacy-payload");

        String newCiphertext = phase2.encrypt("rotated-payload");
        assertThat(EncryptedEnvelopeCodec.decode(newCiphertext).kid()).isEqualTo("v2");
        assertThat(phase2.decrypt(newCiphertext)).isEqualTo("rotated-payload");
        assertThatThrownBy(() -> phase2.encrypt(null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> phase2.decrypt(null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void textEncryptorDataCipherSupportsSpringDeluxAndColonPrefixedExternalEncryptors() {
        TextEncryptor deluxV1 = Encryptors.delux("pass-1", KeyGenerators.string().generateKey());
        TextEncryptor deluxV2 = Encryptors.delux("pass-2", KeyGenerators.string().generateKey());

        DataCipher rotatedDelux = new TextEncryptorDataCipher(
                "SPRING-DELUX",
                "v2",
                Map.of("v1", deluxV1, "v2", deluxV2));
        String v1Ct = new TextEncryptorDataCipher("SPRING-DELUX", "v1", deluxV1).encrypt("hello");
        assertThat(rotatedDelux.decrypt(v1Ct)).isEqualTo("hello");
        assertThat(rotatedDelux.decrypt(rotatedDelux.encrypt("world"))).isEqualTo("world");

        // Simulate an externally-versioned Vault Transit TextEncryptor whose output contains colons & padding
        TextEncryptor simulatedVault = new TextEncryptor() {
            @Override
            public String encrypt(String text) {
                return "vault:v3:" + text + "+padding==";
            }

            @Override
            public String decrypt(String encryptedText) {
                assertThat(encryptedText).startsWith("vault:v3:").endsWith("+padding==");
                return encryptedText.substring("vault:v3:".length(),
                        encryptedText.length() - "+padding==".length());
            }
        };

        DataCipher vaultCipher = new TextEncryptorDataCipher("VAULT-TRANSIT", simulatedVault);
        String envelope = vaultCipher.encrypt("secret:with:colons");
        assertThat(EncryptedEnvelopeCodec.decode(envelope).kid()).isNull();
        assertThat(vaultCipher.decrypt(envelope)).isEqualTo("secret:with:colons");
        assertThatThrownBy(() -> vaultCipher.encrypt(null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> vaultCipher.decrypt(null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void delegatingDataCipherRoutesAcrossNoopAesGcmAndSpringAdapters() {
        KeyRepository keys = InMemoryKeyRepository.builder()
                .addKey(AesGcmDataCipher.ALGORITHM, "k1", KeyMaterialLoader.generateKey())
                .primaryKid(AesGcmDataCipher.ALGORITHM, "k1")
                .build();

        DataCipher noop = new NoopDataCipher();
        DataCipher aesGcm = new AesGcmDataCipher(keys);
        DataCipher springBytes = new BytesEncryptorDataCipher(
                "SPRING-STRONGER",
                Encryptors.stronger("pw", KeyGenerators.string().generateKey()));

        String noopCt = noop.encrypt("from-noop");
        String springCt = springBytes.encrypt("from-spring");

        DelegatingDataCipher delegating = new DelegatingDataCipher(
                AesGcmDataCipher.ALGORITHM,
                Map.of(
                        NoopDataCipher.ALGORITHM, noop,
                        AesGcmDataCipher.ALGORITHM, aesGcm,
                        "SPRING-STRONGER", springBytes
                ));

        // Decrypts historical ciphertexts from all registered algorithms
        assertThat(delegating.decrypt(noopCt)).isEqualTo("from-noop");
        assertThat(delegating.decrypt(springCt)).isEqualTo("from-spring");

        // New writes use primary algorithm (AES-256-GCM)
        String primaryCt = delegating.encrypt("fresh-write");
        assertThat(EncryptedEnvelopeCodec.decode(primaryCt).algorithmId())
                .isEqualTo(AesGcmDataCipher.ALGORITHM);
        assertThat(delegating.decrypt(primaryCt)).isEqualTo("fresh-write");

        assertThatThrownBy(() -> noop.encrypt(null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> noop.decrypt(null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> delegating.encrypt(null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> delegating.decrypt(null)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void keyMaterialLoaderLoadsStrictKeyFileAndRejectsPermissiveFile(@TempDir Path tempDir) throws IOException {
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
    }
}

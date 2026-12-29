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

import com.nimbusds.jose.Algorithm;
import com.nimbusds.jose.EncryptionMethod;
import com.nimbusds.jose.JOSEObject;
import com.nimbusds.jose.JWEAlgorithm;
import com.nimbusds.jose.JWEHeader;
import com.nimbusds.jose.JWEObject;
import com.nimbusds.jose.PlainObject;
import com.nimbusds.jose.crypto.DirectDecrypter;
import com.nimbusds.jose.util.Base64URL;
import org.eulerframework.security.crypto.policy.DataEncryptionPolicy;
import org.eulerframework.security.jwk.InMemoryJwkRepository;
import org.eulerframework.security.jwk.JwkRepository;
import org.eulerframework.security.jwk.JwkStatus;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.encrypt.TextEncryptor;
import org.springframework.security.crypto.keygen.KeyGenerators;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DataEncryptorAndKeyRotationTest {

    @Test
    void jweDataEncryptorDecouplesKeyRepositoryFromConsumerEncryptionKidAndProtectsAad() throws Exception {
        byte[] keyV1 = KeyGenerators.secureRandom(32).generateKey();
        byte[] keyV2 = KeyGenerators.secureRandom(32).generateKey();
        byte[] webhookKey = KeyGenerators.secureRandom(32).generateKey();

        // Single shared JwkRepository holds multiple ACTIVE A256GCM keys with zero primary coupling
        JwkRepository sharedRepo = InMemoryJwkRepository.builder()
                .addKey(JweDataEncryptor.DEFAULT_ALGORITHM, "k1", keyV1)
                .addKey(JweDataEncryptor.DEFAULT_ALGORITHM, "k2", keyV2)
                .addKey(JweDataEncryptor.DEFAULT_ALGORITHM, "webhook-01", webhookKey)
                .build();

        AtomicReference<String> dbKid = new AtomicReference<>("k1");
        DataEncryptor dbEncryptor = new JweDataEncryptor(EncryptionMethod.A256GCM, sharedRepo, dbKid::get);
        DataEncryptor webhookEncryptor = new JweDataEncryptor(sharedRepo, "webhook-01");

        // Usable directly as Spring Security's TextEncryptor
        TextEncryptor asSpringTextEncryptor = dbEncryptor;
        String ctFromV1 = asSpringTextEncryptor.encrypt("sensitive-email@example.com");
        String webhookCt = webhookEncryptor.encrypt("whsec_live_secret");
        assertThat(ctFromV1).isNotEqualTo("sensitive-email@example.com");
        assertThat(JWEObject.parse(webhookCt).getHeader().getKeyID()).isEqualTo("webhook-01");
        assertThat(webhookEncryptor.decrypt(webhookCt)).isEqualTo("whsec_live_secret");

        // Verify 100% standard RFC 7516 JWE Compact interoperability with raw Nimbus
        JWEObject parsedV1 = JWEObject.parse(ctFromV1);
        assertThat(parsedV1.getHeader().getAlgorithm()).isEqualTo(JWEAlgorithm.DIR);
        assertThat(parsedV1.getHeader().getEncryptionMethod()).isEqualTo(EncryptionMethod.A256GCM);
        assertThat(parsedV1.getHeader().getKeyID()).isEqualTo("k1");
        parsedV1.decrypt(new DirectDecrypter(keyV1));
        assertThat(parsedV1.getPayload().toString()).isEqualTo("sensitive-email@example.com");

        // Rotate dbKid from k1 to k2 without touching KeyRepository or webhookEncryptor
        dbKid.set("k2");
        assertThat(dbEncryptor.decrypt(ctFromV1)).isEqualTo("sensitive-email@example.com");

        String ctFromV2 = dbEncryptor.encrypt("new-secret");
        assertThat(JWEObject.parse(ctFromV2).getHeader().getKeyID()).isEqualTo("k2");
        assertThat(dbEncryptor.decrypt(ctFromV2)).isEqualTo("new-secret");

        // Protected Header AAD integrity: modifying header segment fails GCM tag verification
        String[] jweParts = ctFromV1.split("\\.", -1);
        assertThat(jweParts).hasSize(5);
        Base64URL forgedHeader = new JWEHeader.Builder(JWEAlgorithm.DIR, EncryptionMethod.A256GCM)
                .keyID("k1")
                .customParam("tampered", true)
                .build()
                .toBase64URL();
        String tamperedJwe = forgedHeader + "." + jweParts[1] + "." + jweParts[2] + "." + jweParts[3] + "." + jweParts[4];
        assertThatThrownBy(() -> dbEncryptor.decrypt(tamperedJwe))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("JWE decryption failed");

        // Empty string is valid; null is rejected per TextEncryptor / @NullMarked contract
        assertThat(dbEncryptor.decrypt(dbEncryptor.encrypt(""))).isEmpty();
        assertThatThrownBy(() -> dbEncryptor.encrypt(null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> dbEncryptor.decrypt(null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void plainDataEncryptorProducesStandardRfc7515PlainObject() throws Exception {
        PlainDataEncryptor plain = new PlainDataEncryptor();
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
    void delegatingDataEncryptorSwitchesPolicyDynamicallyAndDecryptsJoseAndLegacyV1Envelopes() throws Exception {
        byte[] sharedAes256Key = KeyGenerators.secureRandom(32).generateKey();
        byte[] secondAes256Key = KeyGenerators.secureRandom(32).generateKey();
        byte[] aes128Key = KeyGenerators.secureRandom(16).generateKey();
        byte[] cbcHs512Key = KeyGenerators.secureRandom(64).generateKey();

        JwkRepository keys = InMemoryJwkRepository.builder()
                .addKey("A256GCM", "euler-00", sharedAes256Key)
                .addKey("A256GCM", "euler-01", secondAes256Key)
                .addKey("A128GCM", "aes128-01", aes128Key)
                .addKey("A256CBC-HS512", "cbc512-01", cbcHs512Key)
                .build();

        PlainDataEncryptor plain = new PlainDataEncryptor();
        JweDataEncryptor a256gcm = new JweDataEncryptor(EncryptionMethod.A256GCM, keys);
        JweDataEncryptor a128gcm = new JweDataEncryptor(EncryptionMethod.A128GCM, keys);
        JweDataEncryptor a256cbcHs512 = new JweDataEncryptor(EncryptionMethod.A256CBC_HS512, keys);

        AtomicReference<DataEncryptionPolicy> policyRef = new AtomicReference<>(
                DataEncryptionPolicy.enabled("A256GCM", "euler-00"));

        DelegatingDataEncryptor delegating = new DelegatingDataEncryptor(
                policyRef::get,
                Map.of(
                        PlainDataEncryptor.ALGORITHM, plain,
                        "A256GCM", a256gcm,
                        "A128GCM", a128gcm,
                        "A256CBC-HS512", a256cbcHs512
                ),
                keys);

        // 1. Policy enabled with (A256GCM, euler-00)
        String ctEuler00 = delegating.encrypt("fresh-a256gcm-write");
        assertThat(JWEObject.parse(ctEuler00).getHeader().getEncryptionMethod()).isEqualTo(EncryptionMethod.A256GCM);
        assertThat(JWEObject.parse(ctEuler00).getHeader().getKeyID()).isEqualTo("euler-00");

        // 2. Switch policy to (A256GCM, euler-01) -> new writes use euler-01, old decrypts seamlessly
        policyRef.set(DataEncryptionPolicy.enabled("A256GCM", "euler-01"));
        String ctEuler01 = delegating.encrypt("rotated-a256gcm-write");
        assertThat(JWEObject.parse(ctEuler01).getHeader().getKeyID()).isEqualTo("euler-01");

        // 3. Switch policy to (A128GCM, aes128-01) and (A256CBC-HS512, cbc512-01)
        policyRef.set(DataEncryptionPolicy.enabled("A128GCM", "aes128-01"));
        String a128Jose = delegating.encrypt("from-a128gcm");
        assertThat(JWEObject.parse(a128Jose).getHeader().getEncryptionMethod()).isEqualTo(EncryptionMethod.A128GCM);

        policyRef.set(DataEncryptionPolicy.enabled("A256CBC-HS512", "cbc512-01"));
        String cbcJose = delegating.encrypt("from-a256cbc-hs512");
        assertThat(JWEObject.parse(cbcJose).getHeader().getEncryptionMethod()).isEqualTo(EncryptionMethod.A256CBC_HS512);

        // 4. Disable encryption -> new writes emit Unsecured JOSE ("alg":"none"), while ALL historical ciphertexts still decrypt!
        policyRef.set(DataEncryptionPolicy.DISABLED);
        String plainJose = delegating.encrypt("from-plain-none");
        assertThat(JOSEObject.parse(plainJose)).isInstanceOf(PlainObject.class);

        assertThat(delegating.decrypt(plainJose)).isEqualTo("from-plain-none");
        assertThat(delegating.decrypt(ctEuler00)).isEqualTo("fresh-a256gcm-write");
        assertThat(delegating.decrypt(ctEuler01)).isEqualTo("rotated-a256gcm-write");
        assertThat(delegating.decrypt(a128Jose)).isEqualTo("from-a128gcm");
        assertThat(delegating.decrypt(cbcJose)).isEqualTo("from-a256cbc-hs512");

        // 5. Historical v1 colon-separated envelopes (legacy AES-256-GCM without AAD + legacy noop)
        String legacyAesEnvelope = buildHistoricalV1AesGcmEnvelope("euler-00", sharedAes256Key, "+8613800138000");
        String legacyNoopEnvelope = buildHistoricalV1NoopEnvelope("legacy-noop-value");

        assertThat(delegating.decrypt(legacyAesEnvelope)).isEqualTo("+8613800138000");
        assertThat(delegating.decrypt(legacyNoopEnvelope)).isEqualTo("legacy-noop-value");

        assertThatThrownBy(() -> delegating.encrypt(null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> delegating.decrypt(null)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void deprecatedKeyCanDecryptHistoricalCiphertextButCannotEncryptNewData() {
        byte[] keyBytes = KeyGenerators.secureRandom(32).generateKey();
        JwkRepository activeRepo = InMemoryJwkRepository.builder()
                .addKey(JweDataEncryptor.DEFAULT_ALGORITHM, "k-rot", keyBytes, JwkStatus.ACTIVE)
                .build();
        String historicalCt = new JweDataEncryptor(activeRepo, "k-rot").encrypt("legacy-secret");

        JwkRepository deprecatedRepo = InMemoryJwkRepository.builder()
                .addKey(JweDataEncryptor.DEFAULT_ALGORITHM, "k-rot", keyBytes, JwkStatus.DEPRECATED)
                .build();
        JweDataEncryptor deprecatedEncryptor = new JweDataEncryptor(deprecatedRepo, "k-rot");

        assertThat(deprecatedEncryptor.decrypt(historicalCt)).isEqualTo("legacy-secret");
        assertThatThrownBy(() -> deprecatedEncryptor.encrypt("new-secret"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("DEPRECATED");

        JwkRepository retiredRepo = InMemoryJwkRepository.builder()
                .addKey(JweDataEncryptor.DEFAULT_ALGORITHM, "k-rot", keyBytes, JwkStatus.RETIRED)
                .build();
        assertThatThrownBy(() -> new JweDataEncryptor(retiredRepo, "k-rot").decrypt(historicalCt))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("RETIRED");
    }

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

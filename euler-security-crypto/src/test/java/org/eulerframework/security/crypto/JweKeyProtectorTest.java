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
import com.nimbusds.jose.JWEAlgorithm;
import com.nimbusds.jose.JWEObject;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.crypto.DirectDecrypter;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.KeyUse;
import com.nimbusds.jose.jwk.OctetSequenceKey;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.ECKeyGenerator;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import org.junit.jupiter.api.Test;

import java.text.ParseException;
import java.util.Date;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class JweKeyProtectorTest {

    @Test
    void wrapAndUnwrapProducesStandardRfc7517EncryptedJwkWithPureJweHeader() throws Exception {
        byte[] masterKey = KeyMaterialLoader.generateKey();
        byte[] dek = KeyMaterialLoader.generateKey();

        KeyProtector protector = new JweKeyProtector("master-01", masterKey);
        String wrapped = protector.wrap("A256GCM", "dek-01", dek);

        // Outer JWE header contains ONLY standard RFC 7516/7517 parameters (zero custom claims)
        JWEObject parsed = JWEObject.parse(wrapped);
        assertThat(parsed.getHeader().getAlgorithm()).isEqualTo(JWEAlgorithm.DIR);
        assertThat(parsed.getHeader().getEncryptionMethod()).isEqualTo(EncryptionMethod.A256GCM);
        assertThat(parsed.getHeader().getKeyID()).isEqualTo("master-01");
        assertThat(parsed.getHeader().getContentType()).isEqualTo("jwk+json");
        assertThat(parsed.getHeader().getCustomParams()).isEmpty();

        // Inner decrypted payload is a standard RFC 7517 symmetric OctetSequenceKey JWK
        parsed.decrypt(new DirectDecrypter(masterKey));
        OctetSequenceKey innerJwk = OctetSequenceKey.parse(parsed.getPayload().toString());
        assertThat(innerJwk.getAlgorithm().getName()).isEqualTo("A256GCM");
        assertThat(innerJwk.getKeyID()).isEqualTo("dek-01");
        assertThat(innerJwk.toByteArray()).containsExactly(dek);

        assertThat(protector.unwrap("a256gcm", "dek-01", wrapped)).containsExactly(dek);

        // Transplanting the Encrypted JWK onto a different kid or alg row fails inner JWK metadata verification
        assertThatThrownBy(() -> protector.unwrap("A256GCM", "dek-02", wrapped))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Encrypted JWK metadata mismatch");
        assertThatThrownBy(() -> protector.unwrap("A128GCM", "dek-01", wrapped))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Encrypted JWK metadata mismatch");
    }

    @Test
    void supportsMasterKeyRotationAndRewrapThroughKeyRepository() throws ParseException {
        byte[] masterV1 = KeyMaterialLoader.generateKey();
        byte[] masterV2 = KeyMaterialLoader.generateKey();
        byte[] dek = KeyMaterialLoader.generateKey();

        KeyProtector v1Protector = new JweKeyProtector("m1", masterV1);
        String wrappedByV1 = v1Protector.wrap("A256GCM", "dek-1", dek);

        KeyRepository rotatedMasters = InMemoryKeyRepository.builder()
                .addKey(JweKeyProtector.MASTER_KEY_ALGORITHM, "m1", masterV1)
                .addKey(JweKeyProtector.MASTER_KEY_ALGORITHM, "m2", masterV2)
                .build();
        KeyProtector v2Protector = new JweKeyProtector(rotatedMasters, "m2");

        assertThat(v2Protector.unwrap("A256GCM", "dek-1", wrappedByV1)).containsExactly(dek);

        String wrappedByV2 = v2Protector.wrap("A256GCM", "dek-2", dek);
        assertThat(JWEObject.parse(wrappedByV2).getHeader().getKeyID()).isEqualTo("m2");
        assertThat(v2Protector.unwrap("A256GCM", "dek-2", wrappedByV2)).containsExactly(dek);

        assertThat(v2Protector.needsRewrap(wrappedByV1)).isTrue();
        assertThat(v2Protector.needsRewrap(wrappedByV2)).isFalse();

        String rewrapped = v2Protector.rewrap("A256GCM", "dek-1", wrappedByV1);
        assertThat(v2Protector.needsRewrap(rewrapped)).isFalse();
        assertThat(JWEObject.parse(rewrapped).getHeader().getKeyID()).isEqualTo("m2");

        // After re-wrap, m1 can be completely removed
        KeyProtector v2OnlyProtector = new JweKeyProtector("m2", masterV2);
        assertThat(v2OnlyProtector.unwrap("A256GCM", "dek-1", rewrapped)).containsExactly(dek);
    }

    @Test
    void wrapAndUnwrapAsymmetricJwksWithKekRotationAndRewrap() throws Exception {
        byte[] masterV1 = KeyMaterialLoader.generateKey();
        byte[] masterV2 = KeyMaterialLoader.generateKey();

        RSAKey rsaJwk = new RSAKeyGenerator(2048)
                .keyID("rsa-sig-01")
                .algorithm(JWSAlgorithm.RS256)
                .keyUse(KeyUse.SIGNATURE)
                .issueTime(new Date(1_700_000_000_000L))
                .generate();
        ECKey ecPublicJwk = new ECKeyGenerator(Curve.P_256)
                .keyID("ec-verify-01")
                .algorithm(JWSAlgorithm.ES256)
                .keyUse(KeyUse.SIGNATURE)
                .generate()
                .toPublicJWK();

        KeyProtector v1Protector = new JweKeyProtector("m1", masterV1);
        String wrappedRsa = v1Protector.wrapJwk(rsaJwk);
        String wrappedEc = v1Protector.wrapJwk(ecPublicJwk);

        JWEObject parsed = JWEObject.parse(wrappedRsa);
        assertThat(parsed.getHeader().getAlgorithm()).isEqualTo(JWEAlgorithm.DIR);
        assertThat(parsed.getHeader().getEncryptionMethod()).isEqualTo(EncryptionMethod.A256GCM);
        assertThat(parsed.getHeader().getKeyID()).isEqualTo("m1");
        assertThat(parsed.getHeader().getContentType()).isEqualTo("jwk+json");

        JWK unwrappedRsa = v1Protector.unwrapJwk(wrappedRsa);
        assertThat(unwrappedRsa).isInstanceOf(RSAKey.class);
        assertThat(unwrappedRsa.isPrivate()).isTrue();
        assertThat(unwrappedRsa.toJSONString()).isEqualTo(rsaJwk.toJSONString());

        JWK unwrappedEc = v1Protector.unwrapJwk(wrappedEc);
        assertThat(unwrappedEc).isInstanceOf(ECKey.class);
        assertThat(unwrappedEc.isPrivate()).isFalse();
        assertThat(unwrappedEc.toJSONString()).isEqualTo(ecPublicJwk.toJSONString());

        // Symmetric unwrap rejects asymmetric JWK envelopes
        assertThatThrownBy(() -> v1Protector.unwrap("A256GCM", "rsa-sig-01", wrappedRsa))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("symmetric JWK");

        // Multi-KEK rotation & rewrapJwk
        KeyRepository rotatedMasters = InMemoryKeyRepository.builder()
                .addKey(JweKeyProtector.MASTER_KEY_ALGORITHM, "m1", masterV1)
                .addKey(JweKeyProtector.MASTER_KEY_ALGORITHM, "m2", masterV2)
                .build();
        KeyProtector v2Protector = new JweKeyProtector(rotatedMasters, "m2");
        assertThat(v2Protector.needsRewrap(wrappedRsa)).isTrue();
        String rewrappedRsa = v2Protector.rewrapJwk(wrappedRsa);
        assertThat(v2Protector.needsRewrap(rewrappedRsa)).isFalse();
        assertThat(JWEObject.parse(rewrappedRsa).getHeader().getKeyID()).isEqualTo("m2");

        KeyProtector v2OnlyProtector = new JweKeyProtector("m2", masterV2);
        assertThat(v2OnlyProtector.unwrapJwk(rewrappedRsa).toJSONString()).isEqualTo(rsaJwk.toJSONString());
    }
}

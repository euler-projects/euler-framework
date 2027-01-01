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
package org.eulerframework.security.jwk.vault;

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
import org.eulerframework.security.jwk.InMemoryJwkRepository;
import org.eulerframework.security.jwk.JwkEntry;
import org.eulerframework.security.jwk.JwkRepository;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.keygen.KeyGenerators;

import java.text.ParseException;
import java.util.Date;

import static org.assertj.core.api.Assertions.assertThat;

class JweJwkProtectorTest {

    @Test
    void wrapAndUnwrapSymmetricJwkProducesStandardRfc7517EncryptedJwkWithPureJweHeader() throws Exception {
        byte[] masterKey = KeyGenerators.secureRandom(32).generateKey();
        byte[] dek = KeyGenerators.secureRandom(32).generateKey();
        JWK dekJwk = new JwkEntry("A256GCM", "dek-01", dek).jwk();

        JwkProtector protector = new JweJwkProtector("master-01", masterKey);
        String wrapped = protector.wrap(dekJwk);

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

        JWK unwrapped = protector.unwrap(wrapped);
        assertThat(unwrapped).isInstanceOf(OctetSequenceKey.class);
        assertThat(((OctetSequenceKey) unwrapped).toByteArray()).containsExactly(dek);
        assertThat(unwrapped.toJSONString()).isEqualTo(dekJwk.toJSONString());
    }

    @Test
    void supportsMasterKeyRotationAndRewrapForSymmetricJwks() throws ParseException {
        byte[] masterV1 = KeyGenerators.secureRandom(32).generateKey();
        byte[] masterV2 = KeyGenerators.secureRandom(32).generateKey();
        byte[] dek = KeyGenerators.secureRandom(32).generateKey();
        JWK dek1 = new JwkEntry("A256GCM", "dek-1", dek).jwk();
        JWK dek2 = new JwkEntry("A256GCM", "dek-2", dek).jwk();

        JwkProtector v1Protector = new JweJwkProtector("m1", masterV1);
        String wrappedByV1 = v1Protector.wrap(dek1);

        JwkRepository rotatedMasters = InMemoryJwkRepository.builder()
                .addKey(JweJwkProtector.MASTER_KEY_ALGORITHM, "m1", masterV1)
                .addKey(JweJwkProtector.MASTER_KEY_ALGORITHM, "m2", masterV2)
                .build();
        JwkProtector v2Protector = new JweJwkProtector(rotatedMasters, "m2");

        assertThat(((OctetSequenceKey) v2Protector.unwrap(wrappedByV1)).toByteArray()).containsExactly(dek);

        String wrappedByV2 = v2Protector.wrap(dek2);
        assertThat(JWEObject.parse(wrappedByV2).getHeader().getKeyID()).isEqualTo("m2");
        assertThat(((OctetSequenceKey) v2Protector.unwrap(wrappedByV2)).toByteArray()).containsExactly(dek);

        assertThat(v2Protector.needsRewrap(wrappedByV1)).isTrue();
        assertThat(v2Protector.needsRewrap(wrappedByV2)).isFalse();

        String rewrapped = v2Protector.rewrap(wrappedByV1);
        assertThat(v2Protector.needsRewrap(rewrapped)).isFalse();
        assertThat(JWEObject.parse(rewrapped).getHeader().getKeyID()).isEqualTo("m2");

        // After re-wrap, m1 can be completely removed
        JwkProtector v2OnlyProtector = new JweJwkProtector("m2", masterV2);
        assertThat(v2OnlyProtector.unwrap(rewrapped).toJSONString()).isEqualTo(dek1.toJSONString());
    }

    @Test
    void wrapAndUnwrapAsymmetricJwksWithKekRotationAndRewrap() throws Exception {
        byte[] masterV1 = KeyGenerators.secureRandom(32).generateKey();
        byte[] masterV2 = KeyGenerators.secureRandom(32).generateKey();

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

        JwkProtector v1Protector = new JweJwkProtector("m1", masterV1);
        String wrappedRsa = v1Protector.wrap(rsaJwk);
        String wrappedEc = v1Protector.wrap(ecPublicJwk);

        JWEObject parsed = JWEObject.parse(wrappedRsa);
        assertThat(parsed.getHeader().getAlgorithm()).isEqualTo(JWEAlgorithm.DIR);
        assertThat(parsed.getHeader().getEncryptionMethod()).isEqualTo(EncryptionMethod.A256GCM);
        assertThat(parsed.getHeader().getKeyID()).isEqualTo("m1");
        assertThat(parsed.getHeader().getContentType()).isEqualTo("jwk+json");

        JWK unwrappedRsa = v1Protector.unwrap(wrappedRsa);
        assertThat(unwrappedRsa).isInstanceOf(RSAKey.class);
        assertThat(unwrappedRsa.isPrivate()).isTrue();
        assertThat(unwrappedRsa.toJSONString()).isEqualTo(rsaJwk.toJSONString());

        JWK unwrappedEc = v1Protector.unwrap(wrappedEc);
        assertThat(unwrappedEc).isInstanceOf(ECKey.class);
        assertThat(unwrappedEc.isPrivate()).isFalse();
        assertThat(unwrappedEc.toJSONString()).isEqualTo(ecPublicJwk.toJSONString());

        // Multi-KEK rotation & rewrap
        JwkRepository rotatedMasters = InMemoryJwkRepository.builder()
                .addKey(JweJwkProtector.MASTER_KEY_ALGORITHM, "m1", masterV1)
                .addKey(JweJwkProtector.MASTER_KEY_ALGORITHM, "m2", masterV2)
                .build();
        JwkProtector v2Protector = new JweJwkProtector(rotatedMasters, "m2");
        assertThat(v2Protector.needsRewrap(wrappedRsa)).isTrue();
        String rewrappedRsa = v2Protector.rewrap(wrappedRsa);
        assertThat(v2Protector.needsRewrap(rewrappedRsa)).isFalse();
        assertThat(JWEObject.parse(rewrappedRsa).getHeader().getKeyID()).isEqualTo("m2");

        JwkProtector v2OnlyProtector = new JweJwkProtector("m2", masterV2);
        assertThat(v2OnlyProtector.unwrap(rewrappedRsa).toJSONString()).isEqualTo(rsaJwk.toJSONString());
    }
}

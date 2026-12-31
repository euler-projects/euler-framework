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
package org.eulerframework.security.crypto.keygen;

import com.nimbusds.jose.EncryptionMethod;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.KeyUse;
import com.nimbusds.jose.jwk.OctetSequenceKey;
import com.nimbusds.jose.jwk.RSAKey;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.keygen.KeyGenerators;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class JwkKeyGeneratorsTest {

    @Test
    void symmetricGeneratorProducesExpectedLengthOctetSequenceKey() {
        SymmetricJwkKeyGenerator gen = JwkKeyGenerators.symmetric(EncryptionMethod.A256GCM);
        assertThat(gen.getAlgorithm()).isEqualTo("A256GCM");
        assertThat(gen.getKeyLength()).isEqualTo(32);

        OctetSequenceKey jwk = gen.generateKey("dek-1");
        assertThat(jwk.getKeyID()).isEqualTo("dek-1");
        assertThat(jwk.getAlgorithm().getName()).isEqualTo("A256GCM");
        assertThat(jwk.getKeyUse()).isEqualTo(KeyUse.ENCRYPTION);
        assertThat(jwk.getIssueTime()).isNotNull();
        assertThat(jwk.toByteArray()).hasSize(32);

        OctetSequenceKey autoKid = gen.generateKey();
        assertThat(autoKid.getKeyID()).isNotBlank();
        assertThat(autoKid.toByteArray()).isNotEqualTo(jwk.toByteArray());

        assertThatThrownBy(() -> JwkKeyGenerators.symmetric(
                EncryptionMethod.A256GCM, KeyGenerators.secureRandom(16)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rsaGeneratorProducesRsaKeyPairAndRejectsWeakSizeOrWrongAlg() {
        RsaJwkKeyGenerator gen = JwkKeyGenerators.rsa(JWSAlgorithm.RS256);
        assertThat(gen.getAlgorithm()).isEqualTo("RS256");
        assertThat(gen.getKeySize()).isEqualTo(RsaJwkKeyGenerator.DEFAULT_KEY_SIZE);

        RSAKey jwk = gen.generateKey("rsa-1");
        assertThat(jwk.getKeyID()).isEqualTo("rsa-1");
        assertThat(jwk.getAlgorithm()).isEqualTo(JWSAlgorithm.RS256);
        assertThat(jwk.getKeyUse()).isEqualTo(KeyUse.SIGNATURE);
        assertThat(jwk.isPrivate()).isTrue();
        assertThat(jwk.size()).isEqualTo(2048);
        assertThat(jwk.getIssueTime()).isNotNull();

        assertThatThrownBy(() -> JwkKeyGenerators.rsa(JWSAlgorithm.RS256, 1024))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> JwkKeyGenerators.rsa(JWSAlgorithm.ES256))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void ecGeneratorMapsCurvesAndProducesEcKeyPair() {
        EcJwkKeyGenerator gen = JwkKeyGenerators.ec(JWSAlgorithm.ES384);
        assertThat(gen.getAlgorithm()).isEqualTo("ES384");
        assertThat(gen.getCurve()).isEqualTo(Curve.P_384);

        ECKey jwk = gen.generateKey("ec-1");
        assertThat(jwk.getKeyID()).isEqualTo("ec-1");
        assertThat(jwk.getAlgorithm()).isEqualTo(JWSAlgorithm.ES384);
        assertThat(jwk.getCurve()).isEqualTo(Curve.P_384);
        assertThat(jwk.getKeyUse()).isEqualTo(KeyUse.SIGNATURE);
        assertThat(jwk.isPrivate()).isTrue();
        assertThat(jwk.getIssueTime()).isNotNull();

        assertThatThrownBy(() -> JwkKeyGenerators.ec(JWSAlgorithm.RS256))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void factoryResolvesByAlgorithmNameAndProvidesDefaults() {
        JWK sym = JwkKeyGenerators.forAlgorithm("a128gcm").generateKey("k-sym");
        assertThat(sym).isInstanceOf(OctetSequenceKey.class);
        assertThat(((OctetSequenceKey) sym).toByteArray()).hasSize(16);

        JWK ec = JwkKeyGenerators.forAlgorithm("es256").generateKey("k-ec");
        assertThat(ec).isInstanceOf(ECKey.class);

        JWK rsa = JwkKeyGenerators.forAlgorithm("PS256").generateKey("k-rsa");
        assertThat(rsa).isInstanceOf(RSAKey.class);

        assertThat(JwkKeyGenerators.symmetricDefaults()).hasSize(6);
        assertThat(JwkKeyGenerators.asymmetricDefaults()).hasSize(9);
        assertThat(JwkKeyGenerators.defaults()).hasSize(15);

        assertThatThrownBy(() -> JwkKeyGenerators.forAlgorithm("UNKNOWN"))
                .isInstanceOf(IllegalArgumentException.class);
    }
}

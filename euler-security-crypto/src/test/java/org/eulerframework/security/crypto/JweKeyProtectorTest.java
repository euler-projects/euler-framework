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
import com.nimbusds.jose.crypto.DirectDecrypter;
import com.nimbusds.jose.jwk.OctetSequenceKey;
import org.junit.jupiter.api.Test;

import java.text.ParseException;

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
                .addKey(JweKeyProtector.MASTER_KEY_ALGORITHM, "m2", masterV2, KeyStatus.ACTIVE, true)
                .build();
        KeyProtector v2Protector = new JweKeyProtector(rotatedMasters);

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
}

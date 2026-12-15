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

import java.nio.charset.StandardCharsets;
import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class EncryptedEnvelopeCodecTest {

    @Test
    void encodeAndDecodeWithKidRoundTrips() {
        byte[] iv = new byte[]{1, 2, 3, 4};
        byte[] ct = "payload".getBytes(StandardCharsets.UTF_8);

        String encoded = EncryptedEnvelopeCodec.encode("AES-256-GCM", "k1", iv, ct);
        EncryptedEnvelopeCodec.Envelope decoded = EncryptedEnvelopeCodec.decode(encoded);

        assertThat(decoded.version()).isEqualTo(EncryptedEnvelopeCodec.VERSION);
        assertThat(decoded.algorithmId()).isEqualTo("AES-256-GCM");
        assertThat(decoded.kid()).isEqualTo("k1");
        assertThat(decoded.bodyParts()).hasSize(2);
        assertThat(decoded.bodyParts().get(0)).containsExactly(iv);
        assertThat(decoded.bodyParts().get(1)).containsExactly(ct);
    }

    @Test
    void encodeAndDecodeWithoutKidOmitsKidField() {
        byte[] body = "plain".getBytes(StandardCharsets.UTF_8);

        String encoded = EncryptedEnvelopeCodec.encode("noop", null, body);
        EncryptedEnvelopeCodec.Envelope decoded = EncryptedEnvelopeCodec.decode(encoded);

        assertThat(decoded.algorithmId()).isEqualTo("noop");
        assertThat(decoded.kid()).isNull();
        assertThat(decoded.bodyParts()).singleElement().isEqualTo(body);
    }

    @Test
    void decodeToleratesUnknownExtraHeaderFields() {
        String headerJson = "{\"v\":1,\"alg\":\"AES-256-GCM\",\"kid\":\"k1\",\"extra\":\"ignored\"}";
        String headerB64 = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(headerJson.getBytes(StandardCharsets.UTF_8));
        String bodyB64 = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(new byte[]{9, 8, 7});

        EncryptedEnvelopeCodec.Envelope decoded = EncryptedEnvelopeCodec.decode(headerB64 + ":" + bodyB64);

        assertThat(decoded.algorithmId()).isEqualTo("AES-256-GCM");
        assertThat(decoded.kid()).isEqualTo("k1");
        assertThat(decoded.bodyParts()).singleElement().isEqualTo(new byte[]{9, 8, 7});
    }

    @Test
    void decodeRejectsMalformedEnvelopes() {
        assertThatThrownBy(() -> EncryptedEnvelopeCodec.decode("only-one-segment"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("at least 2 segments");

        assertThatThrownBy(() -> EncryptedEnvelopeCodec.decode("%%%:abc"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Base64URL");

        String wrongVersion = Base64.getUrlEncoder().withoutPadding()
                .encodeToString("{\"v\":2,\"alg\":\"noop\"}".getBytes(StandardCharsets.UTF_8));
        assertThatThrownBy(() -> EncryptedEnvelopeCodec.decode(wrongVersion + ":YQ"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Unsupported envelope version");
    }
}

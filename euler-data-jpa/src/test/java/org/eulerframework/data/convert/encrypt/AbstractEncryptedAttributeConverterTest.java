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
package org.eulerframework.data.convert.encrypt;

import com.nimbusds.jose.EncryptionMethod;
import org.eulerframework.security.crypto.encrypt.JweTextEncryptor;
import org.eulerframework.security.jwk.InMemoryJwkRepository;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.encrypt.TextEncryptor;
import org.springframework.security.crypto.keygen.KeyGenerators;

import static org.assertj.core.api.Assertions.assertThat;

class AbstractEncryptedAttributeConverterTest {

    private static final class StringEncryptedConverter extends AbstractEncryptedAttributeConverter<String> {

        StringEncryptedConverter(TextEncryptor textEncryptor) {
            super(textEncryptor);
        }

        @Override
        protected String serialize(String value) {
            return value;
        }

        @Override
        protected String deserialize(String plaintext) {
            return plaintext;
        }
    }

    @Test
    void handlesNullOutsideTextEncryptorAndRoundTripsNonNullValues() {
        TextEncryptor encryptor = new JweTextEncryptor(
                InMemoryJwkRepository.builder()
                        .addKey(EncryptionMethod.A256GCM.getName(), "k1", KeyGenerators.secureRandom(32).generateKey())
                        .build(),
                "k1");
        StringEncryptedConverter converter = new StringEncryptedConverter(encryptor);

        assertThat(converter.convertToDatabaseColumn(null)).isNull();
        assertThat(converter.convertToEntityAttribute(null)).isNull();

        String dbValue = converter.convertToDatabaseColumn("alice@example.com");
        assertThat(dbValue).isNotNull().isNotEqualTo("alice@example.com");
        assertThat(converter.convertToEntityAttribute(dbValue)).isEqualTo("alice@example.com");
    }
}

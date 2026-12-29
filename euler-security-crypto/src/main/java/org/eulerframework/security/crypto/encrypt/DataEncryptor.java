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

import org.springframework.security.crypto.encrypt.TextEncryptor;

/**
 * Contract of a string-level data encryptor, extending Spring Security's
 * {@link TextEncryptor} for seamless ecosystem interoperability.
 *
 * <p>An implementation transforms a non-null plaintext {@link String} into a
 * non-null opaque ciphertext {@link String} (typically a self-describing JOSE
 * Compact serialization) and back. Implementations are expected to stamp enough
 * algorithm/key identification into their ciphertext so that a
 * {@link DelegatingDataEncryptor} can pick the right implementation for
 * decrypt.
 *
 * <p>Consistent with {@link TextEncryptor}, neither inputs nor return values
 * may be {@code null}; callers dealing with optional values (such as JPA
 * {@code AttributeConverter}s) must handle {@code null} outside this contract.
 */
public interface DataEncryptor extends TextEncryptor {

    /** Encrypt the non-null plaintext into a non-null ciphertext. */
    @Override
    String encrypt(String plaintext);

    /** Decrypt the non-null ciphertext back into the original non-null plaintext. */
    @Override
    String decrypt(String ciphertext);
}

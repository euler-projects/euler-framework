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

import org.eulerframework.security.jwk.JwkRepository;
import org.eulerframework.security.jwk.JwkStatus;
import org.springframework.security.crypto.encrypt.TextEncryptor;

/**
 * Extension of Spring Security's {@link TextEncryptor} for algorithms that
 * encrypt using an explicit key identifier ({@code kid}) resolved from a
 * {@link JwkRepository}.
 *
 * <p>Allows policy-driven dispatchers such as {@link DelegatingTextEncryptor}
 * to supply the active {@code kid} dynamically on each
 * {@link #encrypt(String, String)} invocation without coupling
 * {@link JwkRepository} to a consumer-specific {@code primary} designation.
 */
public interface KeyedTextEncryptor extends TextEncryptor {

    /**
     * Encrypts {@code plaintext} using the {@link JwkStatus#ACTIVE} key
     * identified by {@code kid}.
     *
     * @param plaintext non-null plaintext string
     * @param kid       non-blank globally unique key identifier
     * @return self-describing compact ciphertext carrying {@code kid}
     */
    String encrypt(String plaintext, String kid);
}

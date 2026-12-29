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

/**
 * Strategy for generating fresh raw symmetric key material for a given keyed
 * encryption algorithm (for example when minting new DEKs in
 * {@code KmsKeyManagementEndpoint}).
 */
@FunctionalInterface
public interface KeyMaterialGenerator {

    /**
     * Generate fresh cryptographically random key material suitable for
     * {@code alg} (matched case-insensitively).
     *
     * @throws IllegalArgumentException if {@code alg} is unknown or unsupported
     */
    byte[] generateKeyMaterial(String alg);
}

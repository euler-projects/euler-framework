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

import org.springframework.util.Assert;

/**
 * Lookup API for data-encryption keys.
 *
 * <p>Key identifiers ({@code kid}) are globally unique across all algorithms,
 * while {@code primary} designation is scoped per algorithm: each algorithm may
 * designate at most one {@link KeyStatus#ACTIVE} key as {@code primary} for new
 * writes, and all {@link KeyStatus#ACTIVE} keys remain eligible to decrypt
 * ciphertexts stamped with their {@code kid}. Algorithms that do not use keys
 * at all (e.g. {@code noop}) are not registered here — they are wired directly
 * into {@link DelegatingDataCipher}.
 */
public interface KeyRepository {

    /**
     * Returns the primary {@link KeyStatus#ACTIVE} key for {@code alg} — the
     * one that new ciphertexts under {@code alg} should be encrypted with.
     * Throws {@link IllegalStateException} when no primary key is registered
     * for {@code alg}.
     */
    KeyEntry getPrimaryKey(String alg);

    /**
     * Returns the {@link KeyStatus#ACTIVE} key identified by its globally
     * unique {@code kid}. Throws {@link IllegalStateException} when no such key
     * is registered or when the key is {@link KeyStatus#DISABLED}.
     */
    KeyEntry getKey(String kid);

    /**
     * Returns the {@link KeyStatus#ACTIVE} key identified by {@code kid} and
     * verifies that its algorithm matches {@code expectedAlg}
     * (case-insensitively), preventing cross-algorithm key confusion.
     */
    default KeyEntry getKey(String expectedAlg, String kid) {
        Assert.hasText(expectedAlg, "expectedAlg must not be blank");
        KeyEntry entry = getKey(kid);
        if (!entry.alg().equalsIgnoreCase(expectedAlg)) {
            throw new IllegalStateException("Key '" + kid + "' belongs to algorithm '"
                    + entry.alg() + "', expected '" + expectedAlg + "'");
        }
        return entry;
    }
}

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

import org.jspecify.annotations.Nullable;
import org.springframework.util.Assert;

import java.util.Locale;

/**
 * Immutable runtime snapshot of the active data-encryption policy consumed by
 * {@link DelegatingDataCipher}.
 *
 * <ul>
 *   <li>When {@code enabled == false} ({@link #DISABLED}): {@code alg} and
 *       {@code kid} are both {@code null}; new writes emit RFC 7515 Unsecured
 *       JOSE via {@link PlainDataCipher} ({@code "alg": "none"}), while
 *       existing encrypted values continue to decrypt via their embedded
 *       {@code kid}.</li>
 *   <li>When {@code enabled == true}: {@code alg} (normalized upper-case JWA
 *       algorithm identifier, e.g. {@code "A256GCM"}) and {@code kid} are both
 *       non-blank, directing new writes to {@link KeyedDataCipher#encrypt(String, String)}.</li>
 * </ul>
 *
 * @param enabled whether data encryption is active for new writes
 * @param alg     target encryption algorithm when {@code enabled}, or {@code null} when disabled
 * @param kid     target {@code kid} in {@link KeyRepository} when {@code enabled}, or {@code null} when disabled
 */
public record DataEncryptionSpec(boolean enabled, @Nullable String alg, @Nullable String kid) {

    /** Canonical disabled (plaintext mode) policy snapshot. */
    public static final DataEncryptionSpec DISABLED = new DataEncryptionSpec(false, null, null);

    /** Creates an enabled policy snapshot with upper-case normalized {@code alg}. */
    public static DataEncryptionSpec enabled(String alg, String kid) {
        Assert.hasText(alg, "alg must not be blank when data encryption is enabled");
        Assert.hasText(kid, "kid must not be blank when data encryption is enabled");
        return new DataEncryptionSpec(true, alg.toUpperCase(Locale.ROOT), kid);
    }

    public DataEncryptionSpec {
        if (enabled) {
            Assert.hasText(alg, "alg must not be blank when data encryption is enabled");
            Assert.hasText(kid, "kid must not be blank when data encryption is enabled");
            alg = alg.toUpperCase(Locale.ROOT);
        }
        else if (alg != null || kid != null) {
            throw new IllegalArgumentException("alg and kid must be null when data encryption is disabled");
        }
    }
}

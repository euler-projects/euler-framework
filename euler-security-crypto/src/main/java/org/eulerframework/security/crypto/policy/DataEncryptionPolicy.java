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
package org.eulerframework.security.crypto.policy;

import org.jspecify.annotations.Nullable;
import org.springframework.util.Assert;

import java.util.Locale;

/**
 * Immutable runtime snapshot of the active data-encryption policy consumed by
 * {@code DelegatingDataEncryptor}.
 *
 * <ul>
 *   <li>When {@code enabled == false} ({@link #DISABLED}): {@code alg} and
 *       {@code kid} are both {@code null}; new writes emit RFC 7515 Unsecured
 *       JOSE via {@code PlainDataEncryptor} ({@code "alg": "none"}), while
 *       existing encrypted values continue to decrypt via their embedded
 *       {@code kid}.</li>
 *   <li>When {@code enabled == true}: {@code alg} (normalized upper-case JWA
 *       algorithm identifier, e.g. {@code "A256GCM"}) and {@code kid} are both
 *       non-blank, directing new writes to {@code KeyedDataEncryptor#encrypt(String, String)}.</li>
 * </ul>
 *
 * @param enabled whether data encryption is active for new writes
 * @param alg     target encryption algorithm when {@code enabled}, or {@code null} when disabled
 * @param kid     target {@code kid} in {@link org.eulerframework.security.jwk.JwkRepository} when {@code enabled}, or {@code null} when disabled
 */
public record DataEncryptionPolicy(boolean enabled, @Nullable String alg, @Nullable String kid) {

    /** Canonical disabled (plaintext mode) policy snapshot. */
    public static final DataEncryptionPolicy DISABLED = new DataEncryptionPolicy(false, null, null);

    /** Creates an enabled policy snapshot with upper-case normalized {@code alg}. */
    public static DataEncryptionPolicy enabled(String alg, String kid) {
        Assert.hasText(alg, "alg must not be blank when data encryption is enabled");
        Assert.hasText(kid, "kid must not be blank when data encryption is enabled");
        return new DataEncryptionPolicy(true, alg.toUpperCase(Locale.ROOT), kid);
    }

    public DataEncryptionPolicy {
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

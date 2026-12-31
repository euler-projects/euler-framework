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
import org.springframework.util.StringUtils;

import java.util.Locale;

/**
 * Immutable runtime snapshot of the active data-encryption policy consumed by
 * {@code DelegatingTextEncryptor}.
 *
 * <ul>
 *   <li>When {@code enabled == false}: new writes emit RFC 7515 Unsecured
 *       JOSE via {@code PlainJoseTextEncryptor} ({@code "alg": "none"}), while
 *       existing encrypted values continue to decrypt via their embedded
 *       {@code kid}. {@code alg} and {@code kid} may optionally retain the
 *       previously configured algorithm and key (either both present or both
 *       {@code null}) so re-enabling encryption seamlessly resumes with the
 *       original key.</li>
 *   <li>When {@code enabled == true}: {@code alg} (normalized upper-case JWA
 *       algorithm identifier, e.g. {@code "A256GCM"}) and {@code kid} are both
 *       non-blank, directing new writes to {@code KeyedTextEncryptor#encrypt(String, String)}.</li>
 * </ul>
 *
 * @param enabled whether data encryption is active for new writes
 * @param alg     target encryption algorithm (normalized upper-case), or {@code null} when unset
 * @param kid     target {@code kid} in {@link org.eulerframework.security.jwk.JwkRepository}, or {@code null} when unset
 */
public record DataEncryptionPolicy(boolean enabled, @Nullable String alg, @Nullable String kid) {

    /** Canonical disabled (plaintext mode) policy snapshot with no retained algorithm or key. */
    public static final DataEncryptionPolicy DISABLED = new DataEncryptionPolicy(false, null, null);

    /** Creates an enabled policy snapshot with upper-case normalized {@code alg}. */
    public static DataEncryptionPolicy enabled(String alg, String kid) {
        Assert.hasText(alg, "alg must not be blank when data encryption is enabled");
        Assert.hasText(kid, "kid must not be blank when data encryption is enabled");
        return new DataEncryptionPolicy(true, alg.toUpperCase(Locale.ROOT), kid);
    }

    /**
     * Creates a disabled policy snapshot optionally retaining the previously
     * configured {@code alg} and {@code kid} (either both non-blank or both
     * {@code null}).
     */
    public static DataEncryptionPolicy disabled(@Nullable String alg, @Nullable String kid) {
        return new DataEncryptionPolicy(false, alg, kid);
    }

    public DataEncryptionPolicy {
        if (enabled) {
            Assert.hasText(alg, "alg must not be blank when data encryption is enabled");
            Assert.hasText(kid, "kid must not be blank when data encryption is enabled");
            alg = alg.toUpperCase(Locale.ROOT);
        }
        else if (StringUtils.hasText(alg) || StringUtils.hasText(kid)) {
            Assert.hasText(alg, "alg and kid must either both be present or both be null");
            Assert.hasText(kid, "alg and kid must either both be present or both be null");
            alg = alg.toUpperCase(Locale.ROOT);
        }
        else {
            alg = null;
            kid = null;
        }
    }
}

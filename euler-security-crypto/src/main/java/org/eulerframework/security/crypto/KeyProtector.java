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

import java.util.Arrays;

/**
 * Key Encryption Key (KEK) envelope-protection SPI for safeguarding raw Data
 * Encryption Keys (DEKs) before they are persisted to a database or external
 * store.
 *
 * <p>Implementations MUST cryptographically bind {@code (alg, kid)} (for
 * example as AEAD Associated Authenticated Data) so that a wrapped DEK row
 * cannot be transplanted across key identifiers in persistent storage.
 *
 * <p>The framework ships {@link JweKeyProtector} for local file/passphrase
 * master keys; cloud deployments may substitute an implementation backed by
 * AWS KMS, Alibaba Cloud KMS or HashiCorp Vault Transit.
 */
public interface KeyProtector {

    /**
     * Wrap (encrypt) raw DEK {@code material} bound to {@code (alg, kid)} under
     * the current primary KEK.
     */
    String wrap(String alg, String kid, byte[] material);

    /**
     * Unwrap (decrypt) previously {@link #wrap wrapped} DEK material and verify
     * its {@code (alg, kid)} binding.
     */
    byte[] unwrap(String alg, String kid, String wrappedMaterial);

    /**
     * Determine whether {@code wrappedMaterial} was wrapped under a retired /
     * non-primary KEK and therefore needs to be re-wrapped during an explicit
     * KEK rotation ({@link KeyManageService#rewrapKeys()}).
     *
     * <p>Defaults to {@code true} so custom implementations that do not inspect
     * envelope headers re-wrap unconditionally when requested.
     */
    default boolean needsRewrap(String wrappedMaterial) {
        return true;
    }

    /**
     * Re-wrap {@code wrappedMaterial} bound to {@code (alg, kid)} under the
     * current primary KEK.
     *
     * <p>Cloud KMS implementations (e.g. AWS KMS {@code ReEncrypt} or Vault
     * Transit {@code rewrap}) may override this method so raw DEK bytes never
     * enter process memory during KEK rotation.
     */
    default String rewrap(String alg, String kid, String wrappedMaterial) {
        byte[] material = unwrap(alg, kid, wrappedMaterial);
        try {
            return wrap(alg, kid, material);
        }
        finally {
            Arrays.fill(material, (byte) 0);
        }
    }
}

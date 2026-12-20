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
package org.eulerframework.security.crypto.web;

/**
 * Shared path constants for the {@code euler-security-crypto} administrative
 * REST endpoint suite (key management as well as data-encryption policy
 * management).
 */
public abstract class CryptoEndpoints {

    /**
     * Configuration property name governing the root path of all crypto
     * administrative REST endpoints.
     */
    public static final String BASE_PATH_PROPERTY = "euler.security.web.endpoint.crypto.base-path";

    /**
     * Default root path for the entire crypto administration endpoint family
     * (must not end with {@code '/'}).
     */
    public static final String DEFAULT_BASE_PATH = "/admin/api/crypto";

    /**
     * Sub-path under {@link #DEFAULT_BASE_PATH} for cryptographic key management.
     */
    public static final String KEYS_SUB_PATH = "/keys";

    /**
     * Sub-path under {@link #DEFAULT_BASE_PATH} for data-encryption policy management.
     */
    public static final String ENCRYPTION_SUB_PATH = "/encryption";

    private CryptoEndpoints() {
    }
}

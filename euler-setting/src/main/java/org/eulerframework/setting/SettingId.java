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
package org.eulerframework.setting;

import org.springframework.util.Assert;

/**
 * Validated composite coordinate {@code (namespace, key)} identifying a
 * runtime setting entry.
 *
 * @param namespace logical module or domain namespace (for example
 *                  {@code "euler.security.crypto"}); max {@value #MAX_NAMESPACE_LENGTH} chars
 * @param key       setting key within {@code namespace} (for example
 *                  {@code "data-encryption"}); max {@value #MAX_KEY_LENGTH} chars
 */
public record SettingId(String namespace, String key) {

    public static final int MAX_NAMESPACE_LENGTH = 128;
    public static final int MAX_KEY_LENGTH = 128;

    public SettingId {
        validateIdentifier("namespace", namespace, MAX_NAMESPACE_LENGTH);
        validateIdentifier("key", key, MAX_KEY_LENGTH);
    }

    public static String validateNamespace(String namespace) {
        validateIdentifier("namespace", namespace, MAX_NAMESPACE_LENGTH);
        return namespace;
    }

    public static String validateKey(String key) {
        validateIdentifier("key", key, MAX_KEY_LENGTH);
        return key;
    }

    private static void validateIdentifier(String fieldName, String value, int maxLength) {
        Assert.hasText(value, fieldName + " must not be blank");
        if (value.length() > maxLength) {
            throw new IllegalArgumentException(fieldName + " exceeds maximum length of "
                    + maxLength + " characters");
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c <= 0x1F || c == 0x7F || Character.isWhitespace(c)) {
                throw new IllegalArgumentException(fieldName
                        + " must not contain whitespace or control characters");
            }
        }
    }
}

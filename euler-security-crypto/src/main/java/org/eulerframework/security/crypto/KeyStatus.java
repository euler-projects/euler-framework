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

/**
 * Availability status of a managed data-encryption key (DEK), orthogonal to
 * {@link KeyEntry#primary()}.
 *
 * <p>Multiple keys under the same algorithm may hold {@link #ACTIVE}
 * simultaneously: the single {@code ACTIVE} key marked {@code primary=true} is
 * selected for new encryptions, while all {@code ACTIVE} keys (primary or
 * non-primary) are eligible to decrypt ciphertexts stamped with their
 * {@code kid}.
 *
 * <p>A {@link #DISABLED} key cannot be {@code primary} and is barred from both
 * encryption and decryption, allowing safe canary observation (with one-click
 * rollback to {@link #ACTIVE}) before physical deletion.
 */
public enum KeyStatus {

    /**
     * Key is enabled: eligible for decryption, and when {@code primary=true},
     * also selected for new encryptions.
     */
    ACTIVE,

    /**
     * Key is soft-disabled: barred from both encryption and decryption, and
     * never allowed to hold {@code primary=true}.
     */
    DISABLED
}

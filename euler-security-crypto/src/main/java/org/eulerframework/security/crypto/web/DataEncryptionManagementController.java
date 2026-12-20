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

import org.eulerframework.security.crypto.DataEncryptionManageService;
import org.eulerframework.security.crypto.DataEncryptionPolicy;
import org.eulerframework.security.crypto.DefaultDataEncryptionPolicy;
import org.eulerframework.security.crypto.IllegalKeyStateTransitionException;
import org.eulerframework.security.crypto.KeyNotFoundException;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Objects;

/**
 * Default administrative REST controller for managing the persistent default
 * data-encryption policy via {@link DataEncryptionManageService}.
 *
 * <p>Intentionally free of Spring Security annotations so {@code euler-security-crypto}
 * imposes no {@code spring-security-core} dependency; authentication and
 * authorization are enforced at the HTTP filter-chain layer across the shared
 * {@code <euler.security.web.endpoint.crypto.base-path>/**} namespace.
 *
 * <h2>Endpoints (relative to {@code <euler.security.web.endpoint.crypto.base-path>/encryption})</h2>
 * <ul>
 *   <li>{@code GET} &mdash; fetch the current {@link DataEncryptionPolicy}</li>
 *   <li>{@code GET /algorithms} &mdash; list supported JWA data-encryption algorithm identifiers</li>
 *   <li>{@code PUT} &mdash; full-overwrite the data-encryption policy</li>
 *   <li>{@code PATCH} &mdash; partially update the data-encryption policy</li>
 * </ul>
 */
@RestController
@RequestMapping("${" + CryptoEndpoints.BASE_PATH_PROPERTY + ":" + CryptoEndpoints.DEFAULT_BASE_PATH + "}" + CryptoEndpoints.ENCRYPTION_SUB_PATH)
public class DataEncryptionManagementController {

    public static final String DEFAULT_PATH = CryptoEndpoints.DEFAULT_BASE_PATH + CryptoEndpoints.ENCRYPTION_SUB_PATH;

    private final DataEncryptionManageService dataEncryptionManageService;

    public DataEncryptionManagementController(DataEncryptionManageService dataEncryptionManageService) {
        this.dataEncryptionManageService = Objects.requireNonNull(
                dataEncryptionManageService, "dataEncryptionManageService must not be null");
    }

    @GetMapping
    public DataEncryptionPolicy getPolicy() {
        return this.dataEncryptionManageService.loadPolicy();
    }

    @GetMapping("/algorithms")
    public List<String> listSupportedAlgorithms() {
        return this.dataEncryptionManageService.supportedAlgorithms();
    }

    @PutMapping
    public DataEncryptionPolicy updatePolicy(@RequestBody DefaultDataEncryptionPolicy request) {
        try {
            return this.dataEncryptionManageService.updatePolicy(request);
        }
        catch (KeyNotFoundException | IllegalArgumentException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ex.getMessage(), ex);
        }
        catch (IllegalKeyStateTransitionException ex) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, ex.getMessage(), ex);
        }
    }

    @PatchMapping
    public DataEncryptionPolicy patchPolicy(@RequestBody DefaultDataEncryptionPolicy request) {
        try {
            return this.dataEncryptionManageService.patchPolicy(request);
        }
        catch (KeyNotFoundException | IllegalArgumentException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ex.getMessage(), ex);
        }
        catch (IllegalKeyStateTransitionException ex) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, ex.getMessage(), ex);
        }
    }
}

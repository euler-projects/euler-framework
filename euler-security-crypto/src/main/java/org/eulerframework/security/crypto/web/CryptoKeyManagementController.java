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

import org.eulerframework.security.crypto.CryptoKey;
import org.eulerframework.security.crypto.DefaultCryptoKey;
import org.eulerframework.security.crypto.IllegalKeyStateTransitionException;
import org.eulerframework.security.crypto.JweDataCipher;
import org.eulerframework.security.crypto.KeyAlreadyExistsException;
import org.eulerframework.security.crypto.KeyManageService;
import org.eulerframework.security.crypto.KeyNotFoundException;
import org.eulerframework.security.crypto.KeyStatus;
import org.eulerframework.security.crypto.PrimaryKeyAlreadyExistsException;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Objects;

/**
 * Default administrative REST controller for managing persistent
 * data-encryption keys via {@link KeyManageService}.
 *
 * <p>Request and response bodies use the pure-POJO service DTO
 * {@link CryptoKey} ({@link DefaultCryptoKey} on inbound {@code @RequestBody}
 * bindings), deliberately keeping internal {@code KeyEntry} snapshots and raw
 * key material out of the web layer. Because {@link KeyManageService} does not
 * accept {@code createKey(CryptoKey)}, {@code POST} delegates to
 * {@link KeyManageService#generateKey(String, String, boolean)} so key bytes
 * are minted strictly server-side.
 *
 * <p>Intentionally free of Spring Security annotations so {@code euler-security-crypto}
 * imposes no {@code spring-security-core} dependency; authentication and
 * authorization are enforced at the HTTP filter-chain layer (by default,
 * {@code euler-boot-autoconfigure} restricts {@code base-path} and
 * {@code base-path/**} to {@code euler.security.web.endpoint.crypto.authorities},
 * defaulting to {@code ["root", "admin"]}).
 *
 * <h2>Endpoints (relative to {@code <euler.security.web.endpoint.crypto.base-path>/keys})</h2>
 * <ul>
 *   <li>{@code GET} ({@code ?alg=}) &mdash; list managed keys as {@link CryptoKey}</li>
 *   <li>{@code GET /{kid}} &mdash; fetch a single key by globally unique {@code kid} as {@link CryptoKey}</li>
 *   <li>{@code POST} &mdash; generate and persist a new {@code ACTIVE} key on the server</li>
 *   <li>{@code PUT /{kid}} &mdash; full-overwrite mutable key state ({@code status} and {@code primary})</li>
 *   <li>{@code PATCH /{kid}} &mdash; partially update mutable key state ({@code status} and/or {@code primary})</li>
 *   <li>{@code DELETE /{kid}} &mdash; delete a non-primary key</li>
 *   <li>{@code POST /rewrap} &mdash; explicitly re-wrap persisted DEKs under the current primary KEK</li>
 * </ul>
 */
@RestController
@RequestMapping("${" + CryptoEndpoints.BASE_PATH_PROPERTY + ":" + CryptoEndpoints.DEFAULT_BASE_PATH + "}" + CryptoEndpoints.KEYS_SUB_PATH)
public class CryptoKeyManagementController {

    public static final String DEFAULT_PATH = CryptoEndpoints.DEFAULT_BASE_PATH + CryptoEndpoints.KEYS_SUB_PATH;

    private final KeyManageService keyManageService;

    public CryptoKeyManagementController(KeyManageService keyManageService) {
        this.keyManageService = Objects.requireNonNull(keyManageService, "keyManageService must not be null");
    }

    @GetMapping
    public List<CryptoKey> listKeys(@RequestParam(name = "alg", required = false) @Nullable String alg) {
        try {
            return this.keyManageService.listKeys(alg);
        }
        catch (IllegalArgumentException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ex.getMessage(), ex);
        }
    }

    @GetMapping("/{kid}")
    public CryptoKey getKey(@PathVariable("kid") String kid) {
        CryptoKey key;
        try {
            key = this.keyManageService.loadKeyByKid(kid);
        }
        catch (IllegalArgumentException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ex.getMessage(), ex);
        }
        if (key == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND,
                    "Key not found with kid '" + kid + "'");
        }
        return key;
    }

    @PostMapping
    public ResponseEntity<CryptoKey> generateKey(
            @RequestBody(required = false) @Nullable DefaultCryptoKey request) {
        if (request != null && request.getStatus() != null && request.getStatus() != KeyStatus.ACTIVE) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Newly generated keys must have ACTIVE status");
        }
        String alg = (request != null && StringUtils.hasText(request.getAlg()))
                ? Objects.requireNonNull(request.getAlg())
                : JweDataCipher.DEFAULT_ALGORITHM;
        String kid = request != null ? request.getKid() : null;
        boolean primary = request != null && Boolean.TRUE.equals(request.getPrimary());
        try {
            CryptoKey created = this.keyManageService.generateKey(alg, kid, primary);
            return ResponseEntity.status(HttpStatus.CREATED).body(created);
        }
        catch (KeyAlreadyExistsException | PrimaryKeyAlreadyExistsException ex) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, ex.getMessage(), ex);
        }
        catch (IllegalArgumentException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ex.getMessage(), ex);
        }
    }

    @PutMapping("/{kid}")
    public CryptoKey updateKey(@PathVariable("kid") String kid,
                               @RequestBody DefaultCryptoKey request) {
        request.setKid(kid);
        try {
            this.keyManageService.updateKey(request);
            CryptoKey updated = this.keyManageService.loadKeyByKid(kid);
            if (updated == null) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "Key not found with kid '" + kid + "'");
            }
            return updated;
        }
        catch (KeyNotFoundException ex) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, ex.getMessage(), ex);
        }
        catch (IllegalKeyStateTransitionException ex) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, ex.getMessage(), ex);
        }
        catch (IllegalArgumentException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ex.getMessage(), ex);
        }
    }

    @PatchMapping("/{kid}")
    public CryptoKey patchKey(@PathVariable("kid") String kid,
                              @RequestBody DefaultCryptoKey request) {
        request.setKid(kid);
        try {
            this.keyManageService.patchKey(request);
            CryptoKey updated = this.keyManageService.loadKeyByKid(kid);
            if (updated == null) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "Key not found with kid '" + kid + "'");
            }
            return updated;
        }
        catch (KeyNotFoundException ex) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, ex.getMessage(), ex);
        }
        catch (IllegalKeyStateTransitionException ex) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, ex.getMessage(), ex);
        }
        catch (IllegalArgumentException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ex.getMessage(), ex);
        }
    }

    @DeleteMapping("/{kid}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteKey(@PathVariable("kid") String kid) {
        try {
            this.keyManageService.deleteKey(kid);
        }
        catch (KeyNotFoundException ex) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, ex.getMessage(), ex);
        }
        catch (IllegalKeyStateTransitionException ex) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, ex.getMessage(), ex);
        }
        catch (IllegalArgumentException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ex.getMessage(), ex);
        }
    }

    @PostMapping("/rewrap")
    public CryptoKeyRewrapView rewrapKeys() {
        int rewrappedCount = this.keyManageService.rewrapKeys();
        return new CryptoKeyRewrapView(rewrappedCount);
    }
}

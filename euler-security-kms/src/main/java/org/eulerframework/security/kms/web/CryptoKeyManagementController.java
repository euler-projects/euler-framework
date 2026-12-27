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
package org.eulerframework.security.kms.web;

import org.eulerframework.security.crypto.DefaultKeyMaterialGenerator;
import org.eulerframework.security.crypto.JweDataCipher;
import org.eulerframework.security.crypto.KeyMaterialGenerator;
import org.eulerframework.security.jwk.DefaultManagedJwk;
import org.eulerframework.security.jwk.IllegalKeyStateTransitionException;
import org.eulerframework.security.jwk.JwkEntry;
import org.eulerframework.security.jwk.JwkManageService;
import org.eulerframework.security.jwk.JwkStatus;
import org.eulerframework.security.jwk.KeyAlreadyExistsException;
import org.eulerframework.security.jwk.KeyNotFoundException;
import org.eulerframework.security.jwk.ManagedJwk;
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
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;

/**
 * Default administrative REST controller for managing persistent cryptographic
 * keys via {@link JwkManageService}.
 *
 * <p>Request and response bodies use the pure-POJO service DTO
 * {@link ManagedJwk} ({@link DefaultManagedJwk} on inbound {@code @RequestBody}
 * bindings), deliberately keeping internal {@link JwkEntry} snapshots and raw
 * key material out of the web layer. On {@code POST}, fresh symmetric key
 * material is minted strictly server-side via {@link KeyMaterialGenerator} and
 * persisted through {@link JwkManageService#createJwk(JwkEntry)}.
 *
 * <p>Intentionally free of Spring Security annotations so {@code euler-security-kms}
 * imposes no {@code spring-security-core} dependency; authentication and
 * authorization are enforced at the HTTP filter-chain layer (by default,
 * {@code euler-boot-autoconfigure} restricts {@code base-path} and
 * {@code base-path/**} to {@code euler.security.web.endpoint.crypto.authorities},
 * defaulting to {@code ["root", "admin"]}).
 *
 * <h2>Endpoints (relative to {@code <euler.security.web.endpoint.crypto.base-path>/keys})</h2>
 * <ul>
 *   <li>{@code GET} ({@code ?alg=}) &mdash; list managed keys as {@link ManagedJwk}</li>
 *   <li>{@code GET /{kid}} &mdash; fetch a single key by globally unique {@code kid} as {@link ManagedJwk}</li>
 *   <li>{@code POST} &mdash; generate and persist a new {@code ACTIVE} key on the server</li>
 *   <li>{@code PUT /{kid}} &mdash; full-overwrite mutable key state ({@code status})</li>
 *   <li>{@code PATCH /{kid}} &mdash; partially update mutable key state ({@code status})</li>
 *   <li>{@code DELETE /{kid}} &mdash; permanently delete a key</li>
 * </ul>
 */
@RestController
@RequestMapping("${" + CryptoEndpoints.BASE_PATH_PROPERTY + ":" + CryptoEndpoints.DEFAULT_BASE_PATH + "}" + CryptoEndpoints.KEYS_SUB_PATH)
public class CryptoKeyManagementController {

    public static final String DEFAULT_PATH = CryptoEndpoints.DEFAULT_BASE_PATH + CryptoEndpoints.KEYS_SUB_PATH;

    private final JwkManageService jwkManageService;
    private final KeyMaterialGenerator keyMaterialGenerator;

    public CryptoKeyManagementController(JwkManageService jwkManageService) {
        this(jwkManageService, new DefaultKeyMaterialGenerator());
    }

    public CryptoKeyManagementController(JwkManageService jwkManageService,
                                         KeyMaterialGenerator keyMaterialGenerator) {
        this.jwkManageService = Objects.requireNonNull(jwkManageService, "jwkManageService must not be null");
        this.keyMaterialGenerator = Objects.requireNonNull(
                keyMaterialGenerator, "keyMaterialGenerator must not be null");
    }

    @GetMapping
    public List<ManagedJwk> listKeys(@RequestParam(name = "alg", required = false) @Nullable String alg) {
        try {
            return this.jwkManageService.listJwks(alg);
        }
        catch (IllegalArgumentException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ex.getMessage(), ex);
        }
    }

    @GetMapping("/{kid}")
    public ManagedJwk getKey(@PathVariable("kid") String kid) {
        ManagedJwk key;
        try {
            key = this.jwkManageService.loadJwkByKid(kid);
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
    public ResponseEntity<ManagedJwk> generateKey(
            @RequestBody(required = false) @Nullable DefaultManagedJwk request) {
        if (request != null && request.getStatus() != null && request.getStatus() != JwkStatus.ACTIVE) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Newly generated keys must have ACTIVE status");
        }
        String alg = (request != null && StringUtils.hasText(request.getAlg()))
                ? Objects.requireNonNull(request.getAlg())
                : JweDataCipher.DEFAULT_ALGORITHM;
        String requestedKid = request != null ? request.getKid() : null;
        String resolvedKid = StringUtils.hasText(requestedKid)
                ? Objects.requireNonNull(requestedKid)
                : UUID.randomUUID().toString();
        try {
            String canonicalAlg = alg.toUpperCase(Locale.ROOT);
            byte[] material = this.keyMaterialGenerator.generateKeyMaterial(canonicalAlg);
            ManagedJwk created = this.jwkManageService.createJwk(
                    new JwkEntry(canonicalAlg, resolvedKid, material, JwkStatus.ACTIVE));
            return ResponseEntity.status(HttpStatus.CREATED).body(created);
        }
        catch (KeyAlreadyExistsException ex) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, ex.getMessage(), ex);
        }
        catch (IllegalArgumentException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ex.getMessage(), ex);
        }
    }

    @PutMapping("/{kid}")
    public ManagedJwk updateKey(@PathVariable("kid") String kid,
                                @RequestBody DefaultManagedJwk request) {
        request.setKid(kid);
        try {
            this.jwkManageService.updateJwk(request);
            ManagedJwk updated = this.jwkManageService.loadJwkByKid(kid);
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
    public ManagedJwk patchKey(@PathVariable("kid") String kid,
                               @RequestBody DefaultManagedJwk request) {
        request.setKid(kid);
        try {
            this.jwkManageService.patchJwk(request);
            ManagedJwk updated = this.jwkManageService.loadJwkByKid(kid);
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
            this.jwkManageService.deleteJwk(kid);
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
}

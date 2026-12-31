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
package org.eulerframework.security.crypto.web.servlet;

import com.nimbusds.jose.EncryptionMethod;
import jakarta.servlet.ServletException;
import org.eulerframework.security.crypto.encrypt.JweTextEncryptor;
import org.eulerframework.security.crypto.policy.DataEncryptionPolicy;
import org.eulerframework.security.crypto.policy.DataEncryptionPolicySource;
import org.eulerframework.security.jwk.IllegalKeyStateTransitionException;
import org.eulerframework.security.jwk.JwkMetadata;
import org.eulerframework.security.jwk.JwkRepository;
import org.eulerframework.security.jwk.JwkStatus;
import org.eulerframework.security.jwk.KeyNotFoundException;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.util.Assert;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.function.RouterFunction;
import org.springframework.web.servlet.function.RouterFunctions;
import org.springframework.web.servlet.function.ServerRequest;
import org.springframework.web.servlet.function.ServerResponse;

import java.io.IOException;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/**
 * Functional Spring WebMVC administrative endpoint for managing the active
 * data-encryption policy directly via {@link DataEncryptionPolicySource} and
 * {@link JwkRepository}.
 *
 * <p>Decoupled from Spring Boot configuration property names: callers (such as
 * {@code euler-boot-autoconfigure}) pass the mount {@code basePath} directly
 * to {@link #routerFunction(String)}.
 *
 * <h2>Routes (relative to {@code basePath})</h2>
 * <ul>
 *   <li>{@code GET <basePath>/encryption-policy} &mdash; fetch the current {@link DataEncryptionPolicy}</li>
 *   <li>{@code PUT <basePath>/encryption-policy} &mdash; full-overwrite the data-encryption policy</li>
 *   <li>{@code PATCH <basePath>/encryption-policy} &mdash; partially update the data-encryption policy</li>
 *   <li>{@code GET <basePath>/encryption-algorithms} &mdash; list supported JWA data-encryption algorithms</li>
 *   <li>{@code GET <basePath>/encryption-keys} ({@code ?alg=}) &mdash; list {@link JwkMetadata} candidates eligible for binding</li>
 *   <li>{@code GET <basePath>/encryption-keys/{kid}} &mdash; fetch {@link JwkMetadata} (including fingerprint) for a single key</li>
 * </ul>
 */
public class DataEncryptionManagementEndpoint {

    private static final int MAX_ALG_LENGTH = 64;
    private static final int MAX_KID_LENGTH = 128;

    private final DataEncryptionPolicySource policySource;
    private final JwkRepository jwkRepository;
    private final Set<String> supportedAlgorithms;
    private final List<String> orderedSupportedAlgorithms;

    public DataEncryptionManagementEndpoint(DataEncryptionPolicySource policySource,
                                            JwkRepository jwkRepository) {
        this(policySource, jwkRepository, defaultSupportedAlgorithms());
    }

    public DataEncryptionManagementEndpoint(DataEncryptionPolicySource policySource,
                                            JwkRepository jwkRepository,
                                            Collection<String> supportedAlgorithms) {
        this.policySource = Objects.requireNonNull(policySource, "policySource must not be null");
        this.jwkRepository = Objects.requireNonNull(jwkRepository, "jwkRepository must not be null");
        Assert.notEmpty(supportedAlgorithms, "supportedAlgorithms must not be empty");
        Set<String> normalized = new LinkedHashSet<>();
        for (String alg : supportedAlgorithms) {
            Assert.hasText(alg, "supported algorithm must not be blank");
            normalized.add(alg.toUpperCase(Locale.ROOT));
        }
        this.supportedAlgorithms = Set.copyOf(normalized);
        this.orderedSupportedAlgorithms = List.copyOf(normalized);
    }

    public RouterFunction<ServerResponse> routerFunction(String basePath) {
        String normalized = normalizeBasePath(basePath);
        String prefix = "/".equals(normalized) ? "" : normalized;
        return RouterFunctions.route()
                .GET(prefix + "/encryption-policy", this::getPolicy)
                .PUT(prefix + "/encryption-policy", this::updatePolicy)
                .PATCH(prefix + "/encryption-policy", this::patchPolicy)
                .GET(prefix + "/encryption-algorithms", this::listSupportedAlgorithms)
                .GET(prefix + "/encryption-keys", this::listAvailableKeys)
                .GET(prefix + "/encryption-keys/{kid}", this::getKeyMetadata)
                .build();
    }

    private ServerResponse getPolicy(ServerRequest request) {
        return ServerResponse.ok()
                .contentType(MediaType.APPLICATION_JSON)
                .body(this.policySource.loadPolicy());
    }

    private ServerResponse listSupportedAlgorithms(ServerRequest request) {
        return ServerResponse.ok()
                .contentType(MediaType.APPLICATION_JSON)
                .body(this.orderedSupportedAlgorithms);
    }

    private ServerResponse listAvailableKeys(ServerRequest request) {
        String alg = request.param("alg").orElse(null);
        try {
            String filterAlg = null;
            if (StringUtils.hasText(alg)) {
                filterAlg = validateAndNormalizeAlg(alg);
                if (!this.supportedAlgorithms.contains(filterAlg)) {
                    return ServerResponse.ok()
                            .contentType(MediaType.APPLICATION_JSON)
                            .body(List.of());
                }
            }
            List<JwkMetadata> keys = this.jwkRepository.loadMetadata(filterAlg).stream()
                    .filter(this::isEligibleEncryptionKey)
                    .toList();
            return ServerResponse.ok()
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(keys);
        }
        catch (IllegalArgumentException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ex.getMessage(), ex);
        }
    }

    private ServerResponse getKeyMetadata(ServerRequest request) {
        String kid = request.pathVariable("kid");
        try {
            String validKid = validateKid(kid);
            JwkMetadata key = this.jwkRepository.getMetadata(validKid);
            if (key == null) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "Key not found with kid '" + validKid + "'");
            }
            return ServerResponse.ok()
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(key);
        }
        catch (IllegalArgumentException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ex.getMessage(), ex);
        }
    }

    private ServerResponse updatePolicy(ServerRequest request) {
        PolicyUpdatePayload payload = readBody(request, PolicyUpdatePayload.class);
        try {
            if (payload.enabled() == null) {
                throw new IllegalArgumentException("enabled must not be null");
            }
            DataEncryptionPolicy current = this.policySource.loadPolicy();
            DataEncryptionPolicy resolved = resolvePolicy(
                    current, payload.enabled(), payload.alg(), payload.kid());
            DataEncryptionPolicy saved = this.policySource.savePolicy(resolved);
            return ServerResponse.ok()
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(saved);
        }
        catch (KeyNotFoundException | IllegalArgumentException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ex.getMessage(), ex);
        }
        catch (IllegalKeyStateTransitionException ex) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, ex.getMessage(), ex);
        }
        catch (UnsupportedOperationException ex) {
            throw new ResponseStatusException(HttpStatus.METHOD_NOT_ALLOWED, ex.getMessage(), ex);
        }
    }

    private ServerResponse patchPolicy(ServerRequest request) {
        PolicyUpdatePayload payload = readBody(request, PolicyUpdatePayload.class);
        try {
            DataEncryptionPolicy current = this.policySource.loadPolicy();
            boolean effectiveEnabled = payload.enabled() != null
                    ? payload.enabled()
                    : current.enabled();
            String effectiveKid = payload.kid() != null
                    ? payload.kid()
                    : current.kid();
            String effectiveAlg;
            if (payload.alg() != null) {
                effectiveAlg = payload.alg();
            }
            else if (payload.kid() != null && !Objects.equals(payload.kid(), current.kid())) {
                effectiveAlg = null;
            }
            else {
                effectiveAlg = current.alg();
            }

            DataEncryptionPolicy resolved = resolvePolicy(
                    current, effectiveEnabled, effectiveAlg, effectiveKid);
            DataEncryptionPolicy saved = this.policySource.savePolicy(resolved);
            return ServerResponse.ok()
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(saved);
        }
        catch (KeyNotFoundException | IllegalArgumentException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ex.getMessage(), ex);
        }
        catch (IllegalKeyStateTransitionException ex) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, ex.getMessage(), ex);
        }
        catch (UnsupportedOperationException ex) {
            throw new ResponseStatusException(HttpStatus.METHOD_NOT_ALLOWED, ex.getMessage(), ex);
        }
    }

    private boolean isEligibleEncryptionKey(JwkMetadata key) {
        if (key.getStatus() != JwkStatus.ACTIVE) {
            return false;
        }
        if (Boolean.FALSE.equals(key.getHasPrivate())) {
            return false;
        }
        String keyAlg = key.getAlg();
        return StringUtils.hasText(key.getKid())
                && StringUtils.hasText(keyAlg)
                && this.supportedAlgorithms.contains(keyAlg.toUpperCase(Locale.ROOT));
    }

    private DataEncryptionPolicy resolvePolicy(DataEncryptionPolicy current,
                                               boolean enabled,
                                               @Nullable String requestedAlg,
                                               @Nullable String requestedKid) {
        if (enabled) {
            return validateAndResolveActivePolicy(requestedAlg, requestedKid);
        }
        // Disabling preserves previously configured alg/kid unless explicitly replaced.
        if (!StringUtils.hasText(requestedAlg) && !StringUtils.hasText(requestedKid)) {
            return DataEncryptionPolicy.disabled(current.alg(), current.kid());
        }
        boolean sameAsCurrentKid = StringUtils.hasText(requestedKid)
                && Objects.equals(requestedKid, current.kid());
        boolean algMatchesCurrent = !StringUtils.hasText(requestedAlg)
                || (current.alg() != null && requestedAlg.equalsIgnoreCase(current.alg()));
        if (sameAsCurrentKid && algMatchesCurrent) {
            return DataEncryptionPolicy.disabled(current.alg(), current.kid());
        }
        if (!StringUtils.hasText(requestedKid) && algMatchesCurrent && current.kid() != null) {
            return DataEncryptionPolicy.disabled(current.alg(), current.kid());
        }
        DataEncryptionPolicy validated = validateAndResolveActivePolicy(requestedAlg, requestedKid);
        return DataEncryptionPolicy.disabled(validated.alg(), validated.kid());
    }

    private DataEncryptionPolicy validateAndResolveActivePolicy(@Nullable String requestedAlg,
                                                                @Nullable String requestedKid) {
        if (!StringUtils.hasText(requestedKid)) {
            throw new IllegalArgumentException("kid is required when data encryption is enabled");
        }
        String validKid = validateKid(requestedKid);
        JwkMetadata key = this.jwkRepository.getMetadata(validKid);
        if (key == null) {
            throw new KeyNotFoundException(validKid);
        }
        if (key.getStatus() != JwkStatus.ACTIVE) {
            throw new IllegalKeyStateTransitionException("Key '" + validKid
                    + "' has status " + key.getStatus()
                    + " and cannot be bound to active data encryption; choose an ACTIVE key");
        }
        if (Boolean.FALSE.equals(key.getHasPrivate())) {
            throw new IllegalArgumentException("Key '" + validKid
                    + "' does not contain secret key material and cannot be bound to data encryption");
        }
        String keyAlg = validateAndNormalizeAlg(
                Objects.requireNonNull(key.getAlg(), "Persisted key has null alg"));
        if (!this.supportedAlgorithms.contains(keyAlg)) {
            throw new IllegalArgumentException("Key '" + validKid + "' uses algorithm '" + keyAlg
                    + "', which is not a supported data-encryption algorithm; supported: "
                    + this.orderedSupportedAlgorithms);
        }
        if (StringUtils.hasText(requestedAlg)) {
            String normalizedRequestedAlg = validateAndNormalizeAlg(requestedAlg);
            if (!this.supportedAlgorithms.contains(normalizedRequestedAlg)) {
                throw new IllegalArgumentException("Unsupported data-encryption algorithm '" + requestedAlg
                        + "'; supported: " + this.orderedSupportedAlgorithms);
            }
            if (!keyAlg.equals(normalizedRequestedAlg)) {
                throw new IllegalArgumentException("Key '" + validKid + "' belongs to algorithm '"
                        + keyAlg + "', expected '" + normalizedRequestedAlg + "'");
            }
        }
        return DataEncryptionPolicy.enabled(keyAlg, validKid);
    }

    private static <T> T readBody(ServerRequest request, Class<T> bodyType) {
        try {
            return request.body(bodyType);
        }
        catch (HttpMessageNotReadableException | ServletException | IOException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid request body", ex);
        }
    }

    private static String normalizeBasePath(String basePath) {
        Assert.hasText(basePath, "basePath must not be blank");
        String path = basePath.trim();
        if (path.length() > 1 && path.endsWith("/")) {
            throw new IllegalArgumentException("basePath must not end with '/': '" + basePath + "'");
        }
        return path.startsWith("/") ? path : "/" + path;
    }

    private static String validateAndNormalizeAlg(String alg) {
        Assert.hasText(alg, "alg must not be blank");
        if (alg.length() > MAX_ALG_LENGTH) {
            throw new IllegalArgumentException("alg exceeds maximum length of " + MAX_ALG_LENGTH + " characters");
        }
        for (int i = 0; i < alg.length(); i++) {
            char c = alg.charAt(i);
            if (c <= 0x1F || c == 0x7F || Character.isWhitespace(c)) {
                throw new IllegalArgumentException("alg must not contain whitespace or control characters");
            }
        }
        return alg.toUpperCase(Locale.ROOT);
    }

    private static String validateKid(@Nullable String kid) {
        Assert.hasText(kid, "kid must not be blank");
        String nonNullKid = Objects.requireNonNull(kid);
        if (nonNullKid.length() > MAX_KID_LENGTH) {
            throw new IllegalArgumentException("kid exceeds maximum length of " + MAX_KID_LENGTH + " characters");
        }
        for (int i = 0; i < nonNullKid.length(); i++) {
            char c = nonNullKid.charAt(i);
            if (c <= 0x1F || c == 0x7F || c == '/' || Character.isWhitespace(c)) {
                throw new IllegalArgumentException("kid must not contain whitespace, '/' or control characters");
            }
        }
        return nonNullKid;
    }

    private static List<String> defaultSupportedAlgorithms() {
        return JweTextEncryptor.SUPPORTED_ENCRYPTION_METHODS.stream()
                .map(EncryptionMethod::getName)
                .toList();
    }

    private record PolicyUpdatePayload(@Nullable Boolean enabled,
                                       @Nullable String alg,
                                       @Nullable String kid) {
    }
}

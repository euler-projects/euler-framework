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
package org.eulerframework.security.jwk;

import com.nimbusds.jose.Algorithm;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.KeyUse;
import com.nimbusds.jose.jwk.OctetSequenceKey;
import org.jspecify.annotations.Nullable;
import org.springframework.util.Assert;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Collection;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Immutable runtime snapshot of a single RFC 7517 {@link JWK} (symmetric
 * {@code kty=oct} or asymmetric {@code RSA/EC/OKP}) managed by the framework.
 *
 * <p>Bundles the Nimbus {@link JWK} (public and/or private/secret key
 * material), its lifecycle {@link JwkStatus}, and a precomputed SHA-256
 * {@code fingerprint} derived via {@link #computeFingerprint(JWK, JwkStatus)}.
 * Persistence-layer audit timestamps ({@code createdDate},
 * {@code modifiedDate}) are intentionally excluded from this domain record.
 *
 * <p>Invariants enforced by the compact constructor:
 * <ul>
 *   <li>{@code jwk}, {@code status} and {@code fingerprint} are non-{@code null};</li>
 *   <li>the JWK carries a non-blank {@code kid}, non-blank {@code alg}, and {@code iat}.</li>
 * </ul>
 */
public record JwkEntry(JWK jwk, JwkStatus status, byte[] fingerprint) {

    /**
     * Convenience constructor that derives the fingerprint via
     * {@link #computeFingerprint(JWK, JwkStatus)}.
     */
    public JwkEntry(JWK jwk, JwkStatus status) {
        this(jwk, status, computeFingerprint(jwk, status));
    }

    /**
     * Convenience constructor for an {@link JwkStatus#ACTIVE} symmetric key
     * ({@code kty=oct}, {@code use=enc}).
     */
    public JwkEntry(String alg, String kid, byte[] material) {
        this(alg, kid, material, JwkStatus.ACTIVE);
    }

    /**
     * Convenience constructor for a symmetric key ({@code kty=oct},
     * {@code use=enc}) with explicit {@link JwkStatus}.
     */
    public JwkEntry(String alg, String kid, byte[] material, JwkStatus status) {
        this(buildSymmetricJwk(alg, kid, material), status);
    }

    public JwkEntry {
        Assert.notNull(jwk, "jwk is required");
        Assert.notNull(status, "status is required");
        Assert.notNull(fingerprint, "fingerprint is required");
        Assert.hasText(jwk.getKeyID(), "kid is required");
        Assert.notNull(jwk.getAlgorithm(), "alg is required");
        Assert.hasText(jwk.getAlgorithm().getName(), "alg is required");
        Assert.notNull(jwk.getIssueTime(), "iat is required");
    }

    /** Shortcut for {@code jwk.getKeyID()}. */
    public String kid() {
        return this.jwk.getKeyID();
    }

    /** Shortcut for {@code jwk.getAlgorithm().getName()}. */
    public String alg() {
        return this.jwk.getAlgorithm().getName();
    }

    /** Shortcut for {@code jwk.getKeyType().getValue()} (e.g. {@code "oct"}, {@code "RSA"}, {@code "EC"}). */
    public String kty() {
        return this.jwk.getKeyType().getValue();
    }

    /** Shortcut for {@code jwk.getKeyUse().identifier()}, or {@code null} when unset. */
    public @Nullable String keyUse() {
        KeyUse use = this.jwk.getKeyUse();
        return use != null ? use.identifier() : null;
    }

    /** Shortcut for {@code jwk.getIssueTime()} as an {@link Instant}. */
    public Instant iat() {
        return this.jwk.getIssueTime().toInstant();
    }

    /** {@code true} when the JWK carries private or symmetric secret key material. */
    public boolean hasPrivateKey() {
        return this.jwk.isPrivate();
    }

    /** {@code true} when {@code use == sig}. */
    public boolean isSignatureKey() {
        return KeyUse.SIGNATURE.equals(this.jwk.getKeyUse());
    }

    /**
     * Extracts raw key bytes from a symmetric {@link OctetSequenceKey}
     * ({@code kty=oct}). Throws {@link IllegalStateException} for asymmetric
     * keys.
     */
    public byte[] material() {
        if (this.jwk instanceof OctetSequenceKey oct) {
            byte[] bytes = oct.toByteArray();
            if (bytes.length == 0) {
                throw new IllegalStateException("Symmetric JWK material is empty (kid=" + kid() + ")");
            }
            return bytes;
        }
        throw new IllegalStateException("Key '" + kid() + "' (kty=" + kty()
                + ") is not a symmetric octet-sequence JWK and has no raw byte[] material");
    }

    /**
     * {@code true} when the entry is still pending: either its status is
     * {@link JwkStatus#PENDING}, or the JWK declares a future {@code nbf}
     * (not-before) claim.
     */
    public boolean isPending() {
        return JwkStatus.PENDING.equals(this.status) ||
                this.jwk.getNotBeforeTime() != null && this.jwk.getNotBeforeTime().after(new Date());
    }

    /**
     * {@code true} when the entry is withdrawn / expired: either its status is
     * {@link JwkStatus#RETIRED}, or the JWK declares an {@code exp}
     * (expiration) claim in the past.
     */
    public boolean isExpired() {
        return JwkStatus.RETIRED.equals(this.status) ||
                this.jwk.getExpirationTime() != null && this.jwk.getExpirationTime().before(new Date());
    }

    /**
     * {@code true} when the entry is currently eligible for active write
     * operations (new encryptions or new signatures): {@code status == ACTIVE}
     * and the {@code nbf}/{@code exp} window is open.
     */
    public boolean isActive() {
        return JwkStatus.ACTIVE.equals(this.status)
                && !isPending()
                && !isExpired();
    }

    /**
     * {@code true} when the entry is eligible to decrypt historical ciphertexts
     * (or unwrap KEK-protected envelopes): {@code status} is
     * {@link JwkStatus#ACTIVE} or {@link JwkStatus#DEPRECATED}, and the
     * {@code nbf}/{@code exp} window is open.
     */
    public boolean canDecrypt() {
        return (JwkStatus.ACTIVE.equals(this.status) || JwkStatus.DEPRECATED.equals(this.status))
                && !isPending()
                && !isExpired();
    }

    @Override
    public String toString() {
        return "JwkEntry{kid=" + this.kid()
                + ", kty=" + this.kty()
                + ", alg=" + this.alg()
                + ", status=" + this.status
                + ", hasPrivate=" + this.hasPrivateKey() + '}';
    }

    /**
     * Derive a stable per-entry SHA-256 fingerprint combining the lifecycle
     * {@link JwkStatus} with the RFC 7638 JWK thumbprint plus the
     * management-layer fields ({@code kid}, {@code alg}, {@code use},
     * {@code iat}).
     *
     * <p>The RFC 7638 thumbprint covers only the key's required members, so
     * public and private variants of an asymmetric key produce identical
     * fingerprints; including status and management metadata guarantees a
     * fingerprint change whenever any framework-visible attribute flips.
     */
    public static byte[] computeFingerprint(JWK jwk, JwkStatus status) {
        Assert.notNull(jwk, "jwk can not be null");
        Assert.notNull(status, "status can not be null");
        String thumbprint = JwkUtils.computeThumbprint(jwk);
        String kid = (jwk.getKeyID() == null) ? "" : jwk.getKeyID();
        String alg = (jwk.getAlgorithm() == null) ? "" : jwk.getAlgorithm().getName();
        String use = (jwk.getKeyUse() == null) ? "" : jwk.getKeyUse().getValue();
        // Align with RFC 7517 NumericDate (seconds) instead of Date#getTime (milliseconds).
        String iat = (jwk.getIssueTime() == null) ? "" : String.valueOf(jwk.getIssueTime().getTime() / 1000L);
        String raw = status.name() + "\n" + kid + "\n" + alg + "\n" + use + "\n" + iat + "\n" + thumbprint;
        try {
            return MessageDigest.getInstance("SHA-256").digest(raw.getBytes(StandardCharsets.UTF_8));
        }
        catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 algorithm not available", ex);
        }
    }

    /**
     * Fold a collection of {@link JwkEntry} instances sorted by {@code kid}
     * into a single aggregate SHA-256 fingerprint via
     * {@link JwkUtils#hashFingerprints(List)}.
     */
    public static String hashFingerprints(Collection<JwkEntry> entries) {
        List<byte[]> fingerprintOrderedByKid = entries.stream()
                .sorted(Comparator.comparing(JwkEntry::kid))
                .map(JwkEntry::fingerprint)
                .toList();
        return JwkUtils.hashFingerprints(fingerprintOrderedByKid);
    }

    private static OctetSequenceKey buildSymmetricJwk(String alg, String kid, byte[] material) {
        Assert.hasText(alg, "alg must not be blank");
        Assert.hasText(kid, "kid must not be blank");
        Assert.notNull(material, "material must not be null");
        if (material.length == 0) {
            throw new IllegalArgumentException("material must not be empty");
        }
        String canonicalAlg = alg.toUpperCase(Locale.ROOT);
        Date iat = Date.from(Instant.now().truncatedTo(ChronoUnit.SECONDS));
        return new OctetSequenceKey.Builder(material)
                .algorithm(new Algorithm(canonicalAlg))
                .keyID(kid)
                .keyUse(KeyUse.ENCRYPTION)
                .issueTime(iat)
                .build();
    }
}

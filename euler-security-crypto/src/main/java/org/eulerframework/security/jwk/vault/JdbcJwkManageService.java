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
package org.eulerframework.security.jwk.vault;

import com.nimbusds.jose.Algorithm;
import com.nimbusds.jose.jwk.JWK;
import org.eulerframework.security.crypto.keygen.JwkKeyGenerator;
import org.eulerframework.security.crypto.keygen.JwkKeyGenerators;
import org.eulerframework.security.jwk.DefaultJwkMetadata;
import org.eulerframework.security.jwk.JwkEntry;
import org.eulerframework.security.jwk.JwkManageService;
import org.eulerframework.security.jwk.JwkMetadata;
import org.eulerframework.security.jwk.JwkStatus;
import org.eulerframework.security.jwk.JwkUtils;
import org.eulerframework.security.jwk.KeyAlreadyExistsException;
import org.eulerframework.security.jwk.KeyNotFoundException;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.util.Assert;
import org.springframework.util.StringUtils;

import java.sql.Timestamp;
import java.text.ParseException;
import java.time.Instant;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Unified pure {@code spring-jdbc} ({@link JdbcOperations}) implementation of
 * {@link JwkManageService} storing RFC 7517 JWKs (symmetric {@code kty=oct}
 * and asymmetric {@code RSA/EC/OKP}) in a relational database table (default
 * {@link #DEFAULT_TABLE_NAME} / {@code crypto_jwk}).
 *
 * <h2>Split key storage ({@code jwk} vs. {@code public_jwk})</h2>
 * <ul>
 *   <li>{@code jwk} ({@code NULL} for public-only entries without private key
 *       material) stores the KEK-protected RFC 7517 §7 Encrypted JWK envelope
 *       carrying private or symmetric secret material.</li>
 *   <li>{@code public_jwk} ({@code NULL} for symmetric {@code kty=oct} entries)
 *       stores the plaintext RFC 7517 public JWK JSON so public-key reads
 *       ({@link #loadPublicJwkByKid(String)}, {@link #listPublicJwks()}) and
 *       asymmetric status mutations never read or decrypt private key material
 *       into JVM memory.</li>
 * </ul>
 *
 * <pre>{@code
 * CREATE TABLE crypto_jwk (
 *     kid           VARCHAR(128) NOT NULL,
 *     kty           VARCHAR(16)  NOT NULL,
 *     alg           VARCHAR(64)  NOT NULL,
 *     key_use       VARCHAR(16)  NULL,
 *     iat           DATETIME(3)  NOT NULL,
 *     status        VARCHAR(32)  NOT NULL,
 *     jwk           LONGTEXT     NULL,
 *     public_jwk    TEXT         NULL,
 *     fingerprint   BLOB         NOT NULL,
 *     created_date  DATETIME(3)  NOT NULL,
 *     modified_date DATETIME(3)  NOT NULL,
 *     PRIMARY KEY (kid),
 *     KEY idx_crypto_jwk_alg (alg),
 *     KEY idx_crypto_jwk_status (status)
 * );
 * }</pre>
 */
public class JdbcJwkManageService implements JwkManageService {

    public static final String DEFAULT_TABLE_NAME = "crypto_jwk";
    public static final int MAX_ALG_LENGTH = 64;
    public static final int MAX_KID_LENGTH = 128;

    private static final Logger log = LoggerFactory.getLogger(JdbcJwkManageService.class);
    private static final Pattern SAFE_TABLE_NAME = Pattern.compile(
            "[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)?");

    // @formatter:off
    private static final String COLUMN_KID           = "kid";
    private static final String COLUMN_KTY           = "kty";
    private static final String COLUMN_ALG           = "alg";
    private static final String COLUMN_KEY_USE       = "key_use";
    private static final String COLUMN_IAT           = "iat";
    private static final String COLUMN_STATUS        = "status";
    private static final String COLUMN_JWK           = "jwk";
    private static final String COLUMN_PUBLIC_JWK    = "public_jwk";
    private static final String COLUMN_FINGERPRINT   = "fingerprint";
    private static final String COLUMN_CREATED_DATE  = "created_date";
    private static final String COLUMN_MODIFIED_DATE = "modified_date";
    private static final String ALIAS_HAS_PRIVATE    = "has_private";
    private static final String HAS_PRIVATE_EXPR     =
            "CASE WHEN " + COLUMN_JWK + " IS NOT NULL THEN 1 ELSE 0 END AS " + ALIAS_HAS_PRIVATE;
    // @formatter:on

    private record MetadataRow(String kid, String kty, String alg, @Nullable String use,
                               boolean hasPrivate, Instant iat, JwkStatus status, byte[] fingerprint) {
    }

    private record PublicRow(String kid, String alg, JwkStatus status, String publicJwkJson) {
    }

    private record PersistedRow(String kid, String alg, JwkStatus status,
                                @Nullable String wrappedJwk, @Nullable String publicJwkJson,
                                byte[] fingerprint) {
    }

    private record StatusMutationRow(String kid, String alg, JwkStatus status,
                                     @Nullable String publicJwkJson) {
    }

    private record EnvelopeRow(String kid, String wrappedJwk) {
    }

    private static final RowMapper<MetadataRow> METADATA_ROW_MAPPER = (rs, rowNum) -> {
        Timestamp iatTs = rs.getTimestamp(COLUMN_IAT);
        return new MetadataRow(
                rs.getString(COLUMN_KID),
                rs.getString(COLUMN_KTY),
                rs.getString(COLUMN_ALG),
                rs.getString(COLUMN_KEY_USE),
                rs.getBoolean(ALIAS_HAS_PRIVATE),
                iatTs != null ? iatTs.toInstant() : Instant.EPOCH,
                JwkStatus.valueOf(rs.getString(COLUMN_STATUS)),
                rs.getBytes(COLUMN_FINGERPRINT));
    };

    private static final RowMapper<PublicRow> PUBLIC_ROW_MAPPER = (rs, rowNum) -> new PublicRow(
            rs.getString(COLUMN_KID),
            rs.getString(COLUMN_ALG),
            JwkStatus.valueOf(rs.getString(COLUMN_STATUS)),
            rs.getString(COLUMN_PUBLIC_JWK));

    private static final RowMapper<PersistedRow> FULL_ROW_MAPPER = (rs, rowNum) -> new PersistedRow(
            rs.getString(COLUMN_KID),
            rs.getString(COLUMN_ALG),
            JwkStatus.valueOf(rs.getString(COLUMN_STATUS)),
            rs.getString(COLUMN_JWK),
            rs.getString(COLUMN_PUBLIC_JWK),
            rs.getBytes(COLUMN_FINGERPRINT));

    private static final RowMapper<StatusMutationRow> STATUS_MUTATION_ROW_MAPPER = (rs, rowNum) -> new StatusMutationRow(
            rs.getString(COLUMN_KID),
            rs.getString(COLUMN_ALG),
            JwkStatus.valueOf(rs.getString(COLUMN_STATUS)),
            rs.getString(COLUMN_PUBLIC_JWK));

    private static final RowMapper<EnvelopeRow> ENVELOPE_ROW_MAPPER = (rs, rowNum) -> new EnvelopeRow(
            rs.getString(COLUMN_KID),
            rs.getString(COLUMN_JWK));

    private static final RowMapper<byte[]> FINGERPRINT_ROW_MAPPER = (rs, rowNum) -> rs.getBytes(COLUMN_FINGERPRINT);

    private final JdbcOperations jdbcOperations;
    private final JwkProtector jwkProtector;
    private final Map<String, JwkKeyGenerator> jwkKeyGenerators;

    private final String selectAllMetadataSql;
    private final String selectMetadataByAlgSql;
    private final String selectMetadataByKidSql;
    private final String selectPublicByKidSql;
    private final String selectActivePublicJwksSql;
    private final String selectStatusMutationByKidSql;
    private final String selectWrappedJwkByKidSql;
    private final String selectAllFullSql;
    private final String selectFullByStatusSql;
    private final String selectFullByKidSql;
    private final String selectFingerprintsSql;
    private final String selectAllEnvelopesSql;
    private final String insertSql;
    private final String updateFullByKidSql;
    private final String updateStatusByKidSql;
    private final String updateWrappedJwkCasSql;
    private final String deleteByKidSql;

    public JdbcJwkManageService(JdbcOperations jdbcOperations, JwkProtector jwkProtector) {
        this(jdbcOperations, jwkProtector, DEFAULT_TABLE_NAME, JwkKeyGenerators.defaults());
    }

    public JdbcJwkManageService(JdbcOperations jdbcOperations,
                                JwkProtector jwkProtector,
                                String tableName) {
        this(jdbcOperations, jwkProtector, tableName, JwkKeyGenerators.defaults());
    }

    public JdbcJwkManageService(JdbcOperations jdbcOperations,
                                JwkProtector jwkProtector,
                                String tableName,
                                Collection<? extends JwkKeyGenerator> jwkKeyGenerators) {
        this.jdbcOperations = Objects.requireNonNull(jdbcOperations, "jdbcOperations must not be null");
        this.jwkProtector = Objects.requireNonNull(jwkProtector, "jwkProtector must not be null");
        this.jwkKeyGenerators = indexGenerators(jwkKeyGenerators);
        Assert.hasText(tableName, "tableName must not be blank");
        if (!SAFE_TABLE_NAME.matcher(tableName).matches()) {
            throw new IllegalArgumentException("Invalid SQL table identifier: " + tableName);
        }

        String metadataCols = String.join(", ",
                COLUMN_KID, COLUMN_KTY, COLUMN_ALG, COLUMN_KEY_USE,
                HAS_PRIVATE_EXPR, COLUMN_IAT, COLUMN_STATUS, COLUMN_FINGERPRINT);
        String publicCols = String.join(", ",
                COLUMN_KID, COLUMN_ALG, COLUMN_STATUS, COLUMN_PUBLIC_JWK);
        String statusMutationCols = String.join(", ",
                COLUMN_KID, COLUMN_ALG, COLUMN_STATUS, COLUMN_PUBLIC_JWK);
        String fullCols = String.join(", ",
                COLUMN_KID, COLUMN_ALG, COLUMN_STATUS,
                COLUMN_JWK, COLUMN_PUBLIC_JWK, COLUMN_FINGERPRINT);

        this.selectAllMetadataSql = String.format(
                "SELECT %s FROM %s ORDER BY %s ASC, %s DESC, %s ASC",
                metadataCols, tableName, COLUMN_ALG, COLUMN_CREATED_DATE, COLUMN_KID);
        this.selectMetadataByAlgSql = String.format(
                "SELECT %s FROM %s WHERE %s = ? ORDER BY %s DESC, %s ASC",
                metadataCols, tableName, COLUMN_ALG, COLUMN_CREATED_DATE, COLUMN_KID);
        this.selectMetadataByKidSql = String.format(
                "SELECT %s FROM %s WHERE %s = ?",
                metadataCols, tableName, COLUMN_KID);
        this.selectPublicByKidSql = String.format(
                "SELECT %s FROM %s WHERE %s = ? AND %s <> ? AND %s IS NOT NULL",
                publicCols, tableName, COLUMN_KID, COLUMN_STATUS, COLUMN_PUBLIC_JWK);
        this.selectActivePublicJwksSql = String.format(
                "SELECT %s FROM %s WHERE %s <> ? AND %s IS NOT NULL ORDER BY %s ASC",
                publicCols, tableName, COLUMN_STATUS, COLUMN_PUBLIC_JWK, COLUMN_KID);
        this.selectStatusMutationByKidSql = String.format(
                "SELECT %s FROM %s WHERE %s = ?",
                statusMutationCols, tableName, COLUMN_KID);
        this.selectWrappedJwkByKidSql = String.format(
                "SELECT %s, %s FROM %s WHERE %s = ?",
                COLUMN_KID, COLUMN_JWK, tableName, COLUMN_KID);
        this.selectAllFullSql = String.format(
                "SELECT %s FROM %s ORDER BY %s DESC, %s ASC",
                fullCols, tableName, COLUMN_CREATED_DATE, COLUMN_KID);
        this.selectFullByStatusSql = String.format(
                "SELECT %s FROM %s WHERE %s = ? ORDER BY %s DESC, %s ASC",
                fullCols, tableName, COLUMN_STATUS, COLUMN_CREATED_DATE, COLUMN_KID);
        this.selectFullByKidSql = String.format(
                "SELECT %s FROM %s WHERE %s = ?",
                fullCols, tableName, COLUMN_KID);
        this.selectFingerprintsSql = String.format(
                "SELECT %s FROM %s ORDER BY %s ASC",
                COLUMN_FINGERPRINT, tableName, COLUMN_KID);
        this.selectAllEnvelopesSql = String.format(
                "SELECT %s, %s FROM %s WHERE %s IS NOT NULL ORDER BY %s ASC",
                COLUMN_KID, COLUMN_JWK, tableName, COLUMN_JWK, COLUMN_KID);
        this.insertSql = String.format(
                "INSERT INTO %s (%s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                tableName, COLUMN_KID, COLUMN_KTY, COLUMN_ALG, COLUMN_KEY_USE,
                COLUMN_IAT, COLUMN_STATUS, COLUMN_JWK, COLUMN_PUBLIC_JWK, COLUMN_FINGERPRINT,
                COLUMN_CREATED_DATE, COLUMN_MODIFIED_DATE);
        this.updateFullByKidSql = String.format(
                "UPDATE %s SET %s = ?, %s = ?, %s = ?, %s = ?, %s = ?, %s = ?, %s = ?, %s = ?, %s = ? WHERE %s = ?",
                tableName, COLUMN_KTY, COLUMN_ALG, COLUMN_KEY_USE,
                COLUMN_IAT, COLUMN_STATUS, COLUMN_JWK, COLUMN_PUBLIC_JWK, COLUMN_FINGERPRINT,
                COLUMN_MODIFIED_DATE, COLUMN_KID);
        this.updateStatusByKidSql = String.format(
                "UPDATE %s SET %s = ?, %s = ?, %s = ? WHERE %s = ?",
                tableName, COLUMN_STATUS, COLUMN_FINGERPRINT, COLUMN_MODIFIED_DATE, COLUMN_KID);
        this.updateWrappedJwkCasSql = String.format(
                "UPDATE %s SET %s = ?, %s = ? WHERE %s = ? AND %s = ?",
                tableName, COLUMN_JWK, COLUMN_MODIFIED_DATE, COLUMN_KID, COLUMN_JWK);
        this.deleteByKidSql = String.format(
                "DELETE FROM %s WHERE %s = ?",
                tableName, COLUMN_KID);
    }

    @Override
    public JwkMetadata generateJwk(JwkMetadata spec) {
        Assert.notNull(spec, "spec must not be null");
        Assert.hasText(spec.getAlg(), "alg must not be blank");
        JwkStatus status = spec.getStatus() != null ? spec.getStatus() : JwkStatus.ACTIVE;
        if (status != JwkStatus.ACTIVE && status != JwkStatus.PENDING) {
            throw new IllegalArgumentException(
                    "Newly generated keys must have ACTIVE or PENDING status, got: " + status);
        }
        String canonicalAlg = validateAndNormalizeAlg(Objects.requireNonNull(spec.getAlg()).trim());
        JwkKeyGenerator generator = this.jwkKeyGenerators.get(canonicalAlg);
        if (generator == null) {
            throw new IllegalArgumentException("Unsupported JWK generation algorithm '"
                    + spec.getAlg() + "'; supported algorithms: " + this.jwkKeyGenerators.keySet());
        }
        String requestedKid = spec.getKid();
        String kid = StringUtils.hasText(requestedKid)
                ? validateKid(requestedKid)
                : UUID.randomUUID().toString();
        JWK generated = generator.generateKey(kid);
        return saveJwk(new JwkEntry(generated, status));
    }

    @Override
    public JwkMetadata saveJwk(JwkEntry entry) {
        Objects.requireNonNull(entry, "entry must not be null");
        String kid = validateKid(entry.kid());
        String canonicalAlg = validateAndNormalizeAlg(entry.alg());

        String wrappedJwk = entry.hasPrivateKey() ? this.jwkProtector.wrap(entry.jwk()) : null;
        String publicJwkJson = extractPublicJwkJson(entry.jwk());
        if (wrappedJwk == null && publicJwkJson == null) {
            throw new IllegalArgumentException("JWK '" + kid + "' has neither private/secret nor public key material");
        }

        byte[] fingerprint = entry.fingerprint();
        Timestamp iatTs = Timestamp.from(entry.iat());
        Timestamp nowTs = Timestamp.from(Instant.now());

        try {
            this.jdbcOperations.update(this.insertSql,
                    kid, entry.kty(), canonicalAlg, entry.keyUse(),
                    iatTs, entry.status().name(), wrappedJwk, publicJwkJson, fingerprint, nowTs, nowTs);
        }
        catch (DuplicateKeyException ex) {
            JwkMetadata existing = loadJwkByKid(kid);
            if (existing != null && StringUtils.hasText(existing.getAlg())) {
                throw new KeyAlreadyExistsException(kid, existing.getAlg());
            }
            throw new KeyAlreadyExistsException(kid);
        }

        DefaultJwkMetadata saved = new DefaultJwkMetadata(
                kid, entry.kty(), canonicalAlg, entry.keyUse(), entry.iat(), entry.hasPrivateKey(),
                entry.status(), JwkUtils.encodeFingerprint(fingerprint));
        log.info("Saved JWK: kty={}, alg={}, kid={}, status={}",
                saved.getKty(), saved.getAlg(), saved.getKid(), saved.getStatus());
        return saved;
    }

    @Override
    public @Nullable JwkMetadata loadJwkByKid(String kid) {
        String validKid = validateKid(kid);
        List<MetadataRow> rows = this.jdbcOperations.query(
                this.selectMetadataByKidSql, METADATA_ROW_MAPPER, validKid);
        return rows.isEmpty() ? null : toJwkMetadata(rows.getFirst());
    }

    @Override
    public List<JwkMetadata> listJwks(@Nullable String alg) {
        List<MetadataRow> rows;
        if (!StringUtils.hasText(alg)) {
            rows = this.jdbcOperations.query(this.selectAllMetadataSql, METADATA_ROW_MAPPER);
        }
        else {
            String canonicalAlg = validateAndNormalizeAlg(alg);
            rows = this.jdbcOperations.query(this.selectMetadataByAlgSql, METADATA_ROW_MAPPER, canonicalAlg);
        }
        return rows.stream().<JwkMetadata>map(JdbcJwkManageService::toJwkMetadata).toList();
    }

    @Override
    public @Nullable JWK loadPublicJwkByKid(String kid) {
        String validKid = validateKid(kid);
        List<PublicRow> rows = this.jdbcOperations.query(
                this.selectPublicByKidSql, PUBLIC_ROW_MAPPER, validKid, JwkStatus.RETIRED.name());
        return rows.isEmpty() ? null : parseAndVerifyPublicJwk(rows.getFirst());
    }

    @Override
    public List<JWK> listPublicJwks() {
        List<PublicRow> rows = this.jdbcOperations.query(
                this.selectActivePublicJwksSql, PUBLIC_ROW_MAPPER, JwkStatus.RETIRED.name());
        return rows.stream().map(JdbcJwkManageService::parseAndVerifyPublicJwk).toList();
    }

    @Override
    public @Nullable JwkEntry loadJwkEntryByKid(String kid) {
        String validKid = validateKid(kid);
        List<PersistedRow> rows = this.jdbcOperations.query(
                this.selectFullByKidSql, FULL_ROW_MAPPER, validKid);
        return rows.isEmpty() ? null : toJwkEntry(rows.getFirst());
    }

    @Override
    public List<JwkEntry> listJwkEntriesByStatus(JwkStatus status) {
        Objects.requireNonNull(status, "status must not be null");
        List<PersistedRow> rows = this.jdbcOperations.query(
                this.selectFullByStatusSql, FULL_ROW_MAPPER, status.name());
        return rows.stream().map(this::toJwkEntry).toList();
    }

    @Override
    public List<JwkEntry> listJwkEntries() {
        List<PersistedRow> rows = this.jdbcOperations.query(this.selectAllFullSql, FULL_ROW_MAPPER);
        return rows.stream().map(this::toJwkEntry).toList();
    }

    @Override
    public void updateJwk(JwkMetadata jwk) {
        Objects.requireNonNull(jwk, "jwk must not be null");
        String kid = validateKid(jwk.getKid());
        JwkStatus status = jwk.getStatus();
        Assert.notNull(status, "status must not be null");

        applyStatusMutation(kid, jwk.getAlg(), status);
        log.info("Updated JWK status: kid={}, status={}", kid, status);
    }

    @Override
    public void updateJwk(JwkEntry entry) {
        Objects.requireNonNull(entry, "entry must not be null");
        String kid = validateKid(entry.kid());
        String canonicalAlg = validateAndNormalizeAlg(entry.alg());

        String wrappedJwk = entry.hasPrivateKey() ? this.jwkProtector.wrap(entry.jwk()) : null;
        String publicJwkJson = extractPublicJwkJson(entry.jwk());
        if (wrappedJwk == null && publicJwkJson == null) {
            throw new IllegalArgumentException("JWK '" + kid + "' has neither private/secret nor public key material");
        }

        byte[] fingerprint = entry.fingerprint();
        Timestamp iatTs = Timestamp.from(entry.iat());
        Timestamp nowTs = Timestamp.from(Instant.now());

        int updated = this.jdbcOperations.update(this.updateFullByKidSql,
                entry.kty(), canonicalAlg, entry.keyUse(),
                iatTs, entry.status().name(), wrappedJwk, publicJwkJson, fingerprint, nowTs, kid);
        if (updated == 0) {
            throw new KeyNotFoundException(kid);
        }
        log.info("Updated JWK: kty={}, alg={}, kid={}, status={}",
                entry.kty(), canonicalAlg, kid, entry.status());
    }

    @Override
    public void patchJwk(JwkMetadata jwk) {
        Objects.requireNonNull(jwk, "jwk must not be null");
        String kid = validateKid(jwk.getKid());

        JwkStatus effective = applyStatusMutation(kid, jwk.getAlg(), jwk.getStatus());
        log.info("Patched JWK: kid={}, status={}", kid, effective);
    }

    @Override
    public void deleteJwk(String kid) {
        String validKid = validateKid(kid);
        int deleted = this.jdbcOperations.update(this.deleteByKidSql, validKid);
        if (deleted == 0) {
            throw new KeyNotFoundException(validKid);
        }
        log.info("Deleted JWK: kid={}", validKid);
    }

    @Override
    public String getFingerprint() {
        List<byte[]> fingerprintsOrderedByKid = this.jdbcOperations.query(
                this.selectFingerprintsSql, FINGERPRINT_ROW_MAPPER);
        return JwkUtils.hashFingerprints(fingerprintsOrderedByKid);
    }

    @Override
    public int rewrapJwks() {
        List<EnvelopeRow> rows = this.jdbcOperations.query(
                this.selectAllEnvelopesSql, ENVELOPE_ROW_MAPPER);
        int count = 0;
        for (EnvelopeRow row : rows) {
            if (!this.jwkProtector.needsRewrap(row.wrappedJwk())) {
                continue;
            }
            String rewrappedJwk = this.jwkProtector.rewrap(row.wrappedJwk());
            Timestamp nowTs = Timestamp.from(Instant.now());
            int updated = this.jdbcOperations.update(this.updateWrappedJwkCasSql,
                    rewrappedJwk, nowTs, row.kid(), row.wrappedJwk());
            if (updated > 0) {
                count++;
            }
        }
        log.info("Re-wrapped {} JWK(s) under current active master key", count);
        return count;
    }

    private JwkStatus applyStatusMutation(String kid,
                                          @Nullable String requestedAlg,
                                          @Nullable JwkStatus requestedStatus) {
        String normalizedRequestedAlg = StringUtils.hasText(requestedAlg)
                ? validateAndNormalizeAlg(requestedAlg)
                : null;

        // Read ONLY metadata + plaintext public_jwk first so asymmetric status
        // updates never fetch or decrypt private keys into JVM memory.
        List<StatusMutationRow> rows = this.jdbcOperations.query(
                this.selectStatusMutationByKidSql, STATUS_MUTATION_ROW_MAPPER, kid);
        if (rows.isEmpty()) {
            throw new KeyNotFoundException(kid);
        }
        StatusMutationRow current = rows.getFirst();
        if (normalizedRequestedAlg != null && !current.alg().equalsIgnoreCase(normalizedRequestedAlg)) {
            throw new IllegalArgumentException("Key algorithm is immutable: key '" + kid
                    + "' belongs to '" + current.alg() + "', not '" + normalizedRequestedAlg + "'");
        }

        JwkStatus effectiveStatus = requestedStatus != null ? requestedStatus : current.status();
        if (effectiveStatus != current.status()) {
            JWK jwkForFingerprint;
            if (StringUtils.hasText(current.publicJwkJson())) {
                // RFC 7638 thumbprint is identical for public and private halves
                jwkForFingerprint = parseAndVerifyPublicJwk(
                        current.kid(), current.alg(), Objects.requireNonNull(current.publicJwkJson()));
            }
            else {
                // Symmetric kty=oct key: no public_jwk, unwrap encrypted jwk to compute thumbprint
                List<EnvelopeRow> envelopes = this.jdbcOperations.query(
                        this.selectWrappedJwkByKidSql, ENVELOPE_ROW_MAPPER, kid);
                if (envelopes.isEmpty() || !StringUtils.hasText(envelopes.getFirst().wrappedJwk())) {
                    throw new IllegalStateException("Key '" + kid + "' is missing wrapped jwk material");
                }
                jwkForFingerprint = unwrapAndVerify(current.kid(), current.alg(), envelopes.getFirst().wrappedJwk());
            }
            byte[] nextFingerprint = JwkEntry.computeFingerprint(jwkForFingerprint, effectiveStatus);
            Timestamp nowTs = Timestamp.from(Instant.now());
            int updated = this.jdbcOperations.update(this.updateStatusByKidSql,
                    effectiveStatus.name(), nextFingerprint, nowTs, kid);
            if (updated == 0) {
                throw new KeyNotFoundException(kid);
            }
        }
        return effectiveStatus;
    }

    private static DefaultJwkMetadata toJwkMetadata(MetadataRow row) {
        return new DefaultJwkMetadata(
                row.kid(), row.kty(), row.alg(), row.use(), row.iat(), row.hasPrivate(),
                row.status(), JwkUtils.encodeFingerprint(row.fingerprint()));
    }

    private JwkEntry toJwkEntry(PersistedRow row) {
        JWK resolved;
        if (StringUtils.hasText(row.wrappedJwk())) {
            resolved = unwrapAndVerify(row.kid(), row.alg(), Objects.requireNonNull(row.wrappedJwk()));
        }
        else if (StringUtils.hasText(row.publicJwkJson())) {
            resolved = parseAndVerifyPublicJwk(row.kid(), row.alg(), Objects.requireNonNull(row.publicJwkJson()));
        }
        else {
            throw new IllegalStateException("Persisted JWK row '" + row.kid()
                    + "' has neither 'jwk' nor 'public_jwk' populated");
        }
        return new JwkEntry(resolved, row.status(), row.fingerprint());
    }

    private JWK unwrapAndVerify(String expectedKid, String expectedAlg, String wrappedJwk) {
        JWK unwrapped = this.jwkProtector.unwrap(wrappedJwk);
        verifyJwkMetadata(expectedKid, expectedAlg, unwrapped, "Encrypted JWK");
        return unwrapped;
    }

    private static JWK parseAndVerifyPublicJwk(PublicRow row) {
        return parseAndVerifyPublicJwk(row.kid(), row.alg(), row.publicJwkJson());
    }

    private static JWK parseAndVerifyPublicJwk(String expectedKid, String expectedAlg, String publicJwkJson) {
        JWK parsed;
        try {
            parsed = JWK.parse(publicJwkJson);
        }
        catch (ParseException ex) {
            throw new IllegalStateException("Malformed public_jwk JSON for kid '" + expectedKid + "'", ex);
        }
        if (parsed.isPrivate()) {
            throw new IllegalStateException("Column public_jwk for kid '" + expectedKid
                    + "' must not contain private or secret key material");
        }
        verifyJwkMetadata(expectedKid, expectedAlg, parsed, "public_jwk");
        return parsed;
    }

    private static void verifyJwkMetadata(String expectedKid, String expectedAlg, JWK jwk, String sourceLabel) {
        Algorithm jwkAlg = jwk.getAlgorithm();
        if (!expectedKid.equals(jwk.getKeyID())
                || jwkAlg == null
                || !expectedAlg.equalsIgnoreCase(jwkAlg.getName())) {
            throw new IllegalStateException("Failed to load JWK: " + sourceLabel + " metadata mismatch "
                    + "(expected alg=" + expectedAlg + ", kid=" + expectedKid
                    + "; actual alg=" + jwkAlg + ", kid=" + jwk.getKeyID() + ")");
        }
    }

    private static @Nullable String extractPublicJwkJson(JWK jwk) {
        JWK publicHalf = jwk.toPublicJWK();
        if (publicHalf == null) {
            return null;
        }
        if (publicHalf.isPrivate()) {
            throw new IllegalStateException("Derived public JWK unexpectedly contains private key material (kid="
                    + jwk.getKeyID() + ")");
        }
        return publicHalf.toJSONString();
    }

    private static Map<String, JwkKeyGenerator> indexGenerators(
            Collection<? extends JwkKeyGenerator> jwkKeyGenerators) {
        Objects.requireNonNull(jwkKeyGenerators, "jwkKeyGenerators must not be null");
        Map<String, JwkKeyGenerator> indexed = new LinkedHashMap<>();
        for (JwkKeyGenerator generator : jwkKeyGenerators) {
            Objects.requireNonNull(generator, "jwkKeyGenerator element must not be null");
            String canonicalAlg = validateAndNormalizeAlg(generator.getAlgorithm());
            if (indexed.put(canonicalAlg, generator) != null) {
                throw new IllegalArgumentException("Duplicate JwkKeyGenerator for algorithm '" + canonicalAlg + "'");
            }
        }
        return Map.copyOf(indexed);
    }

    static String validateAndNormalizeAlg(String alg) {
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

    static String validateKid(@Nullable String kid) {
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
}

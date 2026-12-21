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

import com.nimbusds.jose.jwk.JWK;
import org.eulerframework.security.crypto.KeyAlreadyExistsException;
import org.eulerframework.security.crypto.KeyNotFoundException;
import org.eulerframework.security.crypto.KeyProtector;
import org.eulerframework.security.util.JwkUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.util.Assert;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Pure {@code spring-jdbc} ({@link JdbcOperations}) implementation of
 * {@link JwkManageService} storing KEK-wrapped RFC 7517 JWKs in a relational
 * database table (default {@link #DEFAULT_TABLE_NAME} / {@code crypto_jwk}),
 * aligned with {@link org.eulerframework.security.crypto.JdbcKeyManageService}.
 *
 * <p>This class is deliberately agnostic to OAuth2 or any specific downstream
 * protocol; callers that maintain dedicated JWK stores (such as an OAuth2
 * authorization server using {@code oauth2_jwk}) can instantiate it with a
 * custom {@code tableName}.
 *
 * <p>Free of JPA and {@code TransactionOperations}, depending solely on
 * {@link JdbcOperations} and {@link KeyProtector}.
 *
 * <pre>{@code
 * CREATE TABLE crypto_jwk (
 *     kid           VARCHAR(128) NOT NULL,
 *     iat           DATETIME(3)  NOT NULL,
 *     status        VARCHAR(16)  NOT NULL,
 *     data          LONGTEXT     NOT NULL,
 *     fingerprint   BLOB         NOT NULL,
 *     created_date  DATETIME(3)  NOT NULL,
 *     modified_date DATETIME(3)  NOT NULL,
 *     PRIMARY KEY (kid),
 *     KEY idx_crypto_jwk_status (status)
 * );
 * }</pre>
 */
public class JdbcJwkManageService implements JwkManageService {

    public static final String DEFAULT_TABLE_NAME = "crypto_jwk";
    public static final int MAX_KID_LENGTH = 128;

    private static final Logger log = LoggerFactory.getLogger(JdbcJwkManageService.class);
    private static final Pattern SAFE_TABLE_NAME = Pattern.compile(
            "[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)?");

    // @formatter:off
    private static final String COLUMN_KID           = "kid";
    private static final String COLUMN_IAT           = "iat";
    private static final String COLUMN_STATUS        = "status";
    private static final String COLUMN_DATA          = "data";
    private static final String COLUMN_FINGERPRINT   = "fingerprint";
    private static final String COLUMN_CREATED_DATE  = "created_date";
    private static final String COLUMN_MODIFIED_DATE = "modified_date";
    // @formatter:on

    private record PersistedRow(String kid, Timestamp iat, JwkStatus status, String wrappedData) {
    }

    private record EnvelopeRow(String kid, String wrappedData) {
    }

    private static final RowMapper<PersistedRow> FULL_ROW_MAPPER = (rs, rowNum) -> new PersistedRow(
            rs.getString(COLUMN_KID),
            rs.getTimestamp(COLUMN_IAT),
            JwkStatus.valueOf(rs.getString(COLUMN_STATUS)),
            rs.getString(COLUMN_DATA));

    private static final RowMapper<EnvelopeRow> ENVELOPE_ROW_MAPPER = (rs, rowNum) -> new EnvelopeRow(
            rs.getString(COLUMN_KID),
            rs.getString(COLUMN_DATA));

    private static final RowMapper<byte[]> FINGERPRINT_ROW_MAPPER = (rs, rowNum) -> rs.getBytes(COLUMN_FINGERPRINT);

    private final JdbcOperations jdbcOperations;
    private final KeyProtector keyProtector;

    private final String selectByKidSql;
    private final String selectAllSql;
    private final String selectFingerprintsSql;
    private final String selectAllEnvelopesSql;
    private final String insertSql;
    private final String updateByKidSql;
    private final String updateWrappedDataCasSql;
    private final String deleteByKidSql;

    public JdbcJwkManageService(JdbcOperations jdbcOperations, KeyProtector keyProtector) {
        this(jdbcOperations, keyProtector, DEFAULT_TABLE_NAME);
    }

    public JdbcJwkManageService(JdbcOperations jdbcOperations,
                                KeyProtector keyProtector,
                                String tableName) {
        this.jdbcOperations = Objects.requireNonNull(jdbcOperations, "jdbcOperations must not be null");
        this.keyProtector = Objects.requireNonNull(keyProtector, "keyProtector must not be null");
        Assert.hasText(tableName, "tableName must not be blank");
        if (!SAFE_TABLE_NAME.matcher(tableName).matches()) {
            throw new IllegalArgumentException("Invalid SQL table identifier: " + tableName);
        }

        String fullCols = String.join(", ",
                COLUMN_KID, COLUMN_IAT, COLUMN_STATUS, COLUMN_DATA);

        this.selectByKidSql = String.format(
                "SELECT %s FROM %s WHERE %s = ?",
                fullCols, tableName, COLUMN_KID);
        this.selectAllSql = String.format(
                "SELECT %s FROM %s ORDER BY %s DESC, %s ASC",
                fullCols, tableName, COLUMN_CREATED_DATE, COLUMN_KID);
        this.selectFingerprintsSql = String.format(
                "SELECT %s FROM %s ORDER BY %s ASC",
                COLUMN_FINGERPRINT, tableName, COLUMN_KID);
        this.selectAllEnvelopesSql = String.format(
                "SELECT %s, %s FROM %s ORDER BY %s ASC",
                COLUMN_KID, COLUMN_DATA, tableName, COLUMN_KID);
        this.insertSql = String.format(
                "INSERT INTO %s (%s, %s, %s, %s, %s, %s, %s) VALUES (?, ?, ?, ?, ?, ?, ?)",
                tableName, COLUMN_KID, COLUMN_IAT, COLUMN_STATUS, COLUMN_DATA,
                COLUMN_FINGERPRINT, COLUMN_CREATED_DATE, COLUMN_MODIFIED_DATE);
        this.updateByKidSql = String.format(
                "UPDATE %s SET %s = ?, %s = ?, %s = ?, %s = ?, %s = ? WHERE %s = ?",
                tableName, COLUMN_IAT, COLUMN_STATUS, COLUMN_DATA, COLUMN_FINGERPRINT,
                COLUMN_MODIFIED_DATE, COLUMN_KID);
        this.updateWrappedDataCasSql = String.format(
                "UPDATE %s SET %s = ?, %s = ? WHERE %s = ? AND %s = ?",
                tableName, COLUMN_DATA, COLUMN_MODIFIED_DATE, COLUMN_KID, COLUMN_DATA);
        this.deleteByKidSql = String.format(
                "DELETE FROM %s WHERE %s = ?",
                tableName, COLUMN_KID);
    }

    @Override
    public ManagedJwk createJwk(JwkEntry entry) {
        Assert.notNull(entry, "entry is required");
        return createJwk(DefaultManagedJwk.from(entry));
    }

    @Override
    public ManagedJwk createJwk(ManagedJwk managedJwk) {
        Assert.notNull(managedJwk, "managedJwk is required");
        String kid = validateKid(managedJwk.getKid());
        JWK jwk = managedJwk.getJwk();
        Assert.notNull(jwk, "managedJwk.jwk is required");
        Assert.notNull(jwk.getIssueTime(), "managedJwk.jwk.iat is required");
        JwkStatus status = managedJwk.getStatus();
        Assert.notNull(status, "managedJwk.status is required");

        String wrappedData = this.keyProtector.wrapJwk(jwk);
        byte[] fingerprint = JwkUtils.fingerprint(jwk, status);
        Timestamp iatTs = Timestamp.from(jwk.getIssueTime().toInstant());
        Timestamp nowTs = Timestamp.from(Instant.now());

        try {
            this.jdbcOperations.update(this.insertSql,
                    kid, iatTs, status.name(), wrappedData, fingerprint, nowTs, nowTs);
        }
        catch (DuplicateKeyException ex) {
            throw new KeyAlreadyExistsException(kid);
        }

        log.info("Created JWK: kid={}, alg={}, status={}", kid, jwk.getAlgorithm(), status);
        return new DefaultManagedJwk(kid, jwk, status);
    }

    @Override
    public ManagedJwk getJwk(String kid) {
        String validKid = validateKid(kid);
        List<PersistedRow> rows = this.jdbcOperations.query(
                this.selectByKidSql, FULL_ROW_MAPPER, validKid);
        return rows.isEmpty() ? null : toManagedJwk(rows.getFirst());
    }

    @Override
    public List<ManagedJwk> listJwks() {
        List<PersistedRow> rows = this.jdbcOperations.query(this.selectAllSql, FULL_ROW_MAPPER);
        return rows.stream().<ManagedJwk>map(this::toManagedJwk).toList();
    }

    @Override
    public void updateJwk(JwkEntry entry) {
        Assert.notNull(entry, "entry is required");
        updateJwk(DefaultManagedJwk.from(entry));
    }

    @Override
    public void updateJwk(ManagedJwk managedJwk) {
        Assert.notNull(managedJwk, "managedJwk is required");
        String kid = validateKid(managedJwk.getKid());
        JWK jwk = managedJwk.getJwk();
        Assert.notNull(jwk, "managedJwk.jwk is required");
        Assert.notNull(jwk.getIssueTime(), "managedJwk.jwk.iat is required");
        JwkStatus status = managedJwk.getStatus();
        Assert.notNull(status, "managedJwk.status is required");

        String wrappedData = this.keyProtector.wrapJwk(jwk);
        byte[] fingerprint = JwkUtils.fingerprint(jwk, status);
        Timestamp iatTs = Timestamp.from(jwk.getIssueTime().toInstant());
        Timestamp nowTs = Timestamp.from(Instant.now());

        int updated = this.jdbcOperations.update(this.updateByKidSql,
                iatTs, status.name(), wrappedData, fingerprint, nowTs, kid);
        if (updated == 0) {
            throw new KeyNotFoundException(kid);
        }
        log.info("Updated JWK: kid={}, alg={}, status={}", kid, jwk.getAlgorithm(), status);
    }

    @Override
    public void patchJwk(ManagedJwk managedJwk) {
        Assert.notNull(managedJwk, "managedJwk is required");
        String kid = validateKid(managedJwk.getKid());

        List<PersistedRow> rows = this.jdbcOperations.query(
                this.selectByKidSql, FULL_ROW_MAPPER, kid);
        if (rows.isEmpty()) {
            throw new KeyNotFoundException(kid);
        }

        PersistedRow current = rows.getFirst();
        JwkStatus effectiveStatus = managedJwk.getStatus() != null
                ? managedJwk.getStatus()
                : current.status();

        JWK effectiveJwk;
        String effectiveWrappedData;
        Timestamp effectiveIat;
        if (managedJwk.getJwk() != null) {
            effectiveJwk = managedJwk.getJwk();
            Assert.notNull(effectiveJwk.getIssueTime(), "managedJwk.jwk.iat is required");
            effectiveWrappedData = this.keyProtector.wrapJwk(effectiveJwk);
            effectiveIat = Timestamp.from(effectiveJwk.getIssueTime().toInstant());
        }
        else {
            effectiveJwk = this.keyProtector.unwrapJwk(current.wrappedData());
            effectiveWrappedData = current.wrappedData();
            effectiveIat = current.iat();
        }

        byte[] fingerprint = JwkUtils.fingerprint(effectiveJwk, effectiveStatus);
        Timestamp nowTs = Timestamp.from(Instant.now());

        int updated = this.jdbcOperations.update(this.updateByKidSql,
                effectiveIat, effectiveStatus.name(), effectiveWrappedData, fingerprint, nowTs, kid);
        if (updated == 0) {
            throw new KeyNotFoundException(kid);
        }
        log.info("Patched JWK: kid={}, status={}", kid, effectiveStatus);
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
            if (!this.keyProtector.needsRewrap(row.wrappedData())) {
                continue;
            }
            String rewrappedData = this.keyProtector.rewrapJwk(row.wrappedData());
            Timestamp nowTs = Timestamp.from(Instant.now());
            int updated = this.jdbcOperations.update(this.updateWrappedDataCasSql,
                    rewrappedData, nowTs, row.kid(), row.wrappedData());
            if (updated > 0) {
                count++;
            }
        }
        log.info("Re-wrapped {} JWK(s) under current active master key", count);
        return count;
    }

    private DefaultManagedJwk toManagedJwk(PersistedRow row) {
        JWK unwrapped = this.keyProtector.unwrapJwk(row.wrappedData());
        return new DefaultManagedJwk(row.kid(), unwrapped, row.status());
    }

    static String validateKid(String kid) {
        Assert.hasText(kid, "kid must not be blank");
        if (kid.length() > MAX_KID_LENGTH) {
            throw new IllegalArgumentException("kid exceeds maximum length of " + MAX_KID_LENGTH + " characters");
        }
        for (int i = 0; i < kid.length(); i++) {
            char c = kid.charAt(i);
            if (c <= 0x1F || c == 0x7F || c == '/' || Character.isWhitespace(c)) {
                throw new IllegalArgumentException("kid must not contain whitespace, '/' or control characters");
            }
        }
        return kid;
    }
}

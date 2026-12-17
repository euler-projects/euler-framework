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
package org.eulerframework.security.crypto.jdbc;

import org.eulerframework.security.crypto.CryptoKey;
import org.eulerframework.security.crypto.DefaultCryptoKey;
import org.eulerframework.security.crypto.DefaultKeyMaterialGenerator;
import org.eulerframework.security.crypto.IllegalKeyStateTransitionException;
import org.eulerframework.security.crypto.KeyAlreadyExistsException;
import org.eulerframework.security.crypto.KeyEntry;
import org.eulerframework.security.crypto.KeyManageService;
import org.eulerframework.security.crypto.KeyMaterialGenerator;
import org.eulerframework.security.crypto.KeyNotFoundException;
import org.eulerframework.security.crypto.KeyProtector;
import org.eulerframework.security.crypto.KeyStatus;
import org.eulerframework.security.crypto.PrimaryKeyAlreadyExistsException;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.util.Assert;
import org.springframework.util.StringUtils;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Default JDBC-backed implementation of {@link KeyManageService}.
 *
 * <p>{@code kid} is globally unique across all algorithms ({@code PRIMARY KEY (kid)}),
 * while {@code is_primary} uniqueness is enforced per {@code alg}. Raw DEK bytes
 * are wrapped via {@link KeyProtector} before {@code INSERT} and unwrapped only
 * on internal runtime {@link KeyEntry} loading paths
 * ({@link #loadKeyEntryByKid(String)} and {@link #loadPrimaryKeyEntry(String)});
 * management DTO queries ({@link #loadKeyByKid(String)} and
 * {@link #listKeys(String)}) project metadata columns directly without touching
 * or decrypting {@code wrapped_material}.
 *
 * <p>{@code created_date} and {@code modified_date} are maintained strictly as
 * database-level audit columns and are not exposed on {@link CryptoKey} or
 * {@link KeyEntry}.
 *
 * <h2>Default schema ({@code crypto_key})</h2>
 * <pre>{@code
 * CREATE TABLE crypto_key (
 *     kid              VARCHAR(128) NOT NULL,
 *     alg              VARCHAR(64)  NOT NULL,
 *     status           VARCHAR(32)  NOT NULL,
 *     is_primary       BOOLEAN      NOT NULL,
 *     wrapped_material TEXT         NOT NULL,
 *     created_date     DATETIME(3)  NOT NULL,
 *     modified_date    DATETIME(3)  NOT NULL,
 *     PRIMARY KEY (kid),
 *     KEY idx_crypto_key_alg_primary (alg, is_primary)
 * );
 * }</pre>
 */
public class JdbcKeyManageService implements KeyManageService {

    public static final String DEFAULT_TABLE_NAME = "crypto_key";
    public static final int MAX_ALG_LENGTH = 64;
    public static final int MAX_KID_LENGTH = 128;

    private static final Logger log = LoggerFactory.getLogger(JdbcKeyManageService.class);
    private static final Pattern SAFE_TABLE_NAME = Pattern.compile(
            "[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)?");

    // @formatter:off
    private static final String COLUMN_KID              = "kid";
    private static final String COLUMN_ALG              = "alg";
    private static final String COLUMN_STATUS           = "status";
    private static final String COLUMN_IS_PRIMARY       = "is_primary";
    private static final String COLUMN_WRAPPED_MATERIAL = "wrapped_material";
    private static final String COLUMN_CREATED_DATE     = "created_date";
    private static final String COLUMN_MODIFIED_DATE    = "modified_date";
    // @formatter:on

    private record PersistedRow(String kid, String alg, KeyStatus status, boolean primary, String wrappedMaterial) {
    }

    private record StateRow(String kid, String alg, KeyStatus status, boolean primary) {
    }

    private static final RowMapper<PersistedRow> FULL_ROW_MAPPER = (rs, rowNum) -> new PersistedRow(
            rs.getString(COLUMN_KID),
            rs.getString(COLUMN_ALG),
            KeyStatus.valueOf(rs.getString(COLUMN_STATUS)),
            rs.getBoolean(COLUMN_IS_PRIMARY),
            rs.getString(COLUMN_WRAPPED_MATERIAL));

    private static final RowMapper<StateRow> STATE_ROW_MAPPER = (rs, rowNum) -> new StateRow(
            rs.getString(COLUMN_KID),
            rs.getString(COLUMN_ALG),
            KeyStatus.valueOf(rs.getString(COLUMN_STATUS)),
            rs.getBoolean(COLUMN_IS_PRIMARY));

    private final JdbcOperations jdbcOperations;
    private final TransactionOperations transactionOperations;
    private final KeyProtector keyProtector;
    private final KeyMaterialGenerator keyMaterialGenerator;

    private final String selectAllStateSql;
    private final String selectStateByAlgSql;
    private final String selectStateByKidSql;
    private final String selectAllForUpdateSql;
    private final String selectPrimaryByAlgSql;
    private final String selectByKidSql;
    private final String selectStateByKidForUpdateSql;
    private final String selectStateByAlgForUpdateSql;
    private final String insertSql;
    private final String updateStateByKidSql;
    private final String updateWrappedMaterialByKidSql;
    private final String clearPrimaryByAlgSql;
    private final String deleteByKidSql;

    public JdbcKeyManageService(JdbcOperations jdbcOperations,
                                TransactionOperations transactionOperations,
                                KeyProtector keyProtector) {
        this(jdbcOperations, transactionOperations, keyProtector,
                new DefaultKeyMaterialGenerator(), DEFAULT_TABLE_NAME);
    }

    public JdbcKeyManageService(JdbcOperations jdbcOperations,
                                TransactionOperations transactionOperations,
                                KeyProtector keyProtector,
                                KeyMaterialGenerator keyMaterialGenerator,
                                String tableName) {
        this.jdbcOperations = Objects.requireNonNull(jdbcOperations, "jdbcOperations must not be null");
        this.transactionOperations = Objects.requireNonNull(transactionOperations, "transactionOperations must not be null");
        this.keyProtector = Objects.requireNonNull(keyProtector, "keyProtector must not be null");
        this.keyMaterialGenerator = Objects.requireNonNull(keyMaterialGenerator, "keyMaterialGenerator must not be null");
        Assert.hasText(tableName, "tableName must not be blank");
        if (!SAFE_TABLE_NAME.matcher(tableName).matches()) {
            throw new IllegalArgumentException("Invalid SQL table identifier: " + tableName);
        }

        String fullCols = String.join(", ",
                COLUMN_KID, COLUMN_ALG, COLUMN_STATUS, COLUMN_IS_PRIMARY, COLUMN_WRAPPED_MATERIAL);
        String stateCols = String.join(", ",
                COLUMN_KID, COLUMN_ALG, COLUMN_STATUS, COLUMN_IS_PRIMARY);

        this.selectAllStateSql = String.format(
                "SELECT %s FROM %s ORDER BY %s ASC, %s DESC, %s ASC",
                stateCols, tableName, COLUMN_ALG, COLUMN_CREATED_DATE, COLUMN_KID);
        this.selectStateByAlgSql = String.format(
                "SELECT %s FROM %s WHERE %s = ? ORDER BY %s DESC, %s ASC",
                stateCols, tableName, COLUMN_ALG, COLUMN_CREATED_DATE, COLUMN_KID);
        this.selectStateByKidSql = String.format(
                "SELECT %s FROM %s WHERE %s = ?",
                stateCols, tableName, COLUMN_KID);
        this.selectAllForUpdateSql = String.format(
                "SELECT %s FROM %s ORDER BY %s ASC FOR UPDATE",
                fullCols, tableName, COLUMN_KID);
        this.selectPrimaryByAlgSql = String.format(
                "SELECT %s FROM %s WHERE %s = ? AND %s = TRUE",
                fullCols, tableName, COLUMN_ALG, COLUMN_IS_PRIMARY);
        this.selectByKidSql = String.format(
                "SELECT %s FROM %s WHERE %s = ?",
                fullCols, tableName, COLUMN_KID);
        this.selectStateByKidForUpdateSql = String.format(
                "SELECT %s FROM %s WHERE %s = ? FOR UPDATE",
                stateCols, tableName, COLUMN_KID);
        this.selectStateByAlgForUpdateSql = String.format(
                "SELECT %s FROM %s WHERE %s = ? FOR UPDATE",
                stateCols, tableName, COLUMN_ALG);
        this.insertSql = String.format(
                "INSERT INTO %s (%s, %s, %s, %s, %s, %s, %s) VALUES (?, ?, ?, ?, ?, ?, ?)",
                tableName, COLUMN_KID, COLUMN_ALG, COLUMN_STATUS, COLUMN_IS_PRIMARY,
                COLUMN_WRAPPED_MATERIAL, COLUMN_CREATED_DATE, COLUMN_MODIFIED_DATE);
        this.updateStateByKidSql = String.format(
                "UPDATE %s SET %s = ?, %s = ?, %s = ? WHERE %s = ?",
                tableName, COLUMN_STATUS, COLUMN_IS_PRIMARY, COLUMN_MODIFIED_DATE, COLUMN_KID);
        this.updateWrappedMaterialByKidSql = String.format(
                "UPDATE %s SET %s = ?, %s = ? WHERE %s = ?",
                tableName, COLUMN_WRAPPED_MATERIAL, COLUMN_MODIFIED_DATE, COLUMN_KID);
        this.clearPrimaryByAlgSql = String.format(
                "UPDATE %s SET %s = FALSE, %s = ? WHERE %s = ? AND %s = TRUE",
                tableName, COLUMN_IS_PRIMARY, COLUMN_MODIFIED_DATE, COLUMN_ALG, COLUMN_IS_PRIMARY);
        this.deleteByKidSql = String.format(
                "DELETE FROM %s WHERE %s = ?",
                tableName, COLUMN_KID);
    }

    @Override
    public CryptoKey createKey(KeyEntry entry) {
        Objects.requireNonNull(entry, "entry must not be null");
        String canonicalAlg = validateAndNormalizeAlg(entry.alg());
        String kid = validateKid(entry.kid());

        String wrapped = this.keyProtector.wrap(canonicalAlg, kid, entry.material());
        DefaultCryptoKey created = Objects.requireNonNull(this.transactionOperations.execute(tx -> {
            List<StateRow> existingByKid = this.jdbcOperations.query(
                    this.selectStateByKidForUpdateSql, STATE_ROW_MAPPER, kid);
            if (!existingByKid.isEmpty()) {
                throw new KeyAlreadyExistsException(kid, existingByKid.getFirst().alg());
            }

            if (entry.primary()) {
                List<StateRow> existingForAlg = this.jdbcOperations.query(
                        this.selectStateByAlgForUpdateSql, STATE_ROW_MAPPER, canonicalAlg);
                StateRow existingPrimary = existingForAlg.stream()
                        .filter(StateRow::primary)
                        .findFirst()
                        .orElse(null);
                if (existingPrimary != null) {
                    throw new PrimaryKeyAlreadyExistsException(canonicalAlg, existingPrimary.kid());
                }
            }

            Timestamp nowTs = Timestamp.from(Instant.now());
            try {
                this.jdbcOperations.update(this.insertSql,
                        kid, canonicalAlg, entry.status().name(), entry.primary(), wrapped, nowTs, nowTs);
            }
            catch (DuplicateKeyException ex) {
                throw new KeyAlreadyExistsException(kid);
            }
            return readBackStateRequired(kid);
        }));

        log.info("Created crypto key: alg={}, kid={}, status={}, primary={}",
                created.getAlg(), created.getKid(), created.getStatus(), created.getPrimary());
        return created;
    }

    @Override
    public CryptoKey generateKey(String alg, @Nullable String kid, boolean primary) {
        String canonicalAlg = validateAndNormalizeAlg(alg);
        String resolvedKid = validateKid(StringUtils.hasText(kid) ? kid : UUID.randomUUID().toString());

        byte[] material = this.keyMaterialGenerator.generateKeyMaterial(canonicalAlg);
        return createKey(new KeyEntry(canonicalAlg, resolvedKid, material, KeyStatus.ACTIVE, primary));
    }

    @Override
    public @Nullable CryptoKey loadKeyByKid(String kid) {
        String validKid = validateKid(kid);
        List<StateRow> rows = this.jdbcOperations.query(
                this.selectStateByKidSql, STATE_ROW_MAPPER, validKid);
        return rows.isEmpty() ? null : toCryptoKey(rows.getFirst());
    }

    @Override
    public List<CryptoKey> listKeys(@Nullable String alg) {
        List<StateRow> rows;
        if (!StringUtils.hasText(alg)) {
            rows = this.jdbcOperations.query(this.selectAllStateSql, STATE_ROW_MAPPER);
        }
        else {
            String canonicalAlg = validateAndNormalizeAlg(alg);
            rows = this.jdbcOperations.query(this.selectStateByAlgSql, STATE_ROW_MAPPER, canonicalAlg);
        }
        return rows.stream().<CryptoKey>map(JdbcKeyManageService::toCryptoKey).toList();
    }

    @Override
    public @Nullable KeyEntry loadKeyEntryByKid(String kid) {
        String validKid = validateKid(kid);
        List<PersistedRow> rows = this.jdbcOperations.query(
                this.selectByKidSql, FULL_ROW_MAPPER, validKid);
        return rows.isEmpty() ? null : toKeyEntry(rows.getFirst());
    }

    @Override
    public @Nullable KeyEntry loadPrimaryKeyEntry(String alg) {
        String canonicalAlg = validateAndNormalizeAlg(alg);
        List<PersistedRow> rows = this.jdbcOperations.query(
                this.selectPrimaryByAlgSql, FULL_ROW_MAPPER, canonicalAlg);
        if (rows.isEmpty()) {
            return null;
        }
        if (rows.size() > 1) {
            throw new PrimaryKeyAlreadyExistsException(canonicalAlg, rows.getFirst().kid());
        }
        return toKeyEntry(rows.getFirst());
    }

    @Override
    public void updateKey(CryptoKey key) {
        Objects.requireNonNull(key, "key must not be null");
        String kid = validateKid(key.getKid());
        KeyStatus status = key.getStatus();
        Assert.notNull(status, "status must not be null");
        boolean primary = Boolean.TRUE.equals(key.getPrimary());

        DefaultCryptoKey updated = applyStateMutation(kid, key.getAlg(), status, primary);
        log.info("Updated crypto key: alg={}, kid={}, status={}, primary={}",
                updated.getAlg(), updated.getKid(), updated.getStatus(), updated.getPrimary());
    }

    @Override
    public void patchKey(CryptoKey key) {
        Objects.requireNonNull(key, "key must not be null");
        String kid = validateKid(key.getKid());

        DefaultCryptoKey updated = applyStateMutation(kid, key.getAlg(), key.getStatus(), key.getPrimary());
        log.info("Patched crypto key: alg={}, kid={}, status={}, primary={}",
                updated.getAlg(), updated.getKid(), updated.getStatus(), updated.getPrimary());
    }

    @Override
    public void deleteKey(String kid) {
        String validKid = validateKid(kid);

        this.transactionOperations.executeWithoutResult(tx -> {
            List<StateRow> rows = this.jdbcOperations.query(
                    this.selectStateByKidForUpdateSql, STATE_ROW_MAPPER, validKid);
            if (rows.isEmpty()) {
                throw new KeyNotFoundException(validKid);
            }
            StateRow current = rows.getFirst();
            if (current.primary()) {
                throw new IllegalKeyStateTransitionException("Cannot delete primary key '" + validKid
                        + "' for algorithm '" + current.alg()
                        + "'; promote another ACTIVE key of that algorithm to primary first");
            }
            this.jdbcOperations.update(this.deleteByKidSql, validKid);
        });

        log.info("Deleted crypto key: kid={}", validKid);
    }

    @Override
    public int rewrapKeys() {
        int rewrapped = Objects.requireNonNull(this.transactionOperations.execute(tx -> {
            List<PersistedRow> rows = this.jdbcOperations.query(
                    this.selectAllForUpdateSql, FULL_ROW_MAPPER);
            int count = 0;
            Timestamp nowTs = Timestamp.from(Instant.now());
            for (PersistedRow row : rows) {
                if (!this.keyProtector.needsRewrap(row.wrappedMaterial())) {
                    continue;
                }
                String rewrappedMaterial = this.keyProtector.rewrap(
                        row.alg(), row.kid(), row.wrappedMaterial());
                this.jdbcOperations.update(this.updateWrappedMaterialByKidSql,
                        rewrappedMaterial, nowTs, row.kid());
                count++;
            }
            return count;
        }));
        log.info("Re-wrapped {} crypto key(s) under current primary master key", rewrapped);
        return rewrapped;
    }

    private DefaultCryptoKey applyStateMutation(String kid,
                                                @Nullable String requestedAlg,
                                                @Nullable KeyStatus status,
                                                @Nullable Boolean primary) {
        String normalizedRequestedAlg = StringUtils.hasText(requestedAlg)
                ? validateAndNormalizeAlg(requestedAlg)
                : null;

        return Objects.requireNonNull(this.transactionOperations.execute(tx -> {
            List<StateRow> byKid = this.jdbcOperations.query(
                    this.selectStateByKidForUpdateSql, STATE_ROW_MAPPER, kid);
            if (byKid.isEmpty()) {
                throw new KeyNotFoundException(kid);
            }
            String canonicalAlg = byKid.getFirst().alg();
            if (normalizedRequestedAlg != null && !canonicalAlg.equals(normalizedRequestedAlg)) {
                throw new IllegalArgumentException("Key algorithm is immutable: key '" + kid
                        + "' belongs to '" + canonicalAlg + "', not '" + normalizedRequestedAlg + "'");
            }

            // Lock all rows for the target algorithm so per-algorithm primary transitions serialize cleanly
            List<StateRow> existingForAlg = this.jdbcOperations.query(
                    this.selectStateByAlgForUpdateSql, STATE_ROW_MAPPER, canonicalAlg);
            StateRow current = existingForAlg.stream()
                    .filter(r -> r.kid().equals(kid))
                    .findFirst()
                    .orElseThrow(() -> new KeyNotFoundException(kid));

            KeyStatus effectiveStatus = status != null ? status : current.status();
            boolean effectivePrimary;
            if (primary != null) {
                if (!primary && current.primary()) {
                    throw new IllegalKeyStateTransitionException("Cannot clear primary flag on key '" + kid
                            + "' of algorithm '" + canonicalAlg
                            + "' directly; promote another ACTIVE key of algorithm '" + canonicalAlg
                            + "' to primary instead");
                }
                effectivePrimary = primary;
            }
            else {
                effectivePrimary = current.primary();
            }

            if (current.primary() && effectiveStatus != KeyStatus.ACTIVE) {
                throw new IllegalKeyStateTransitionException("Cannot transition primary key '" + kid
                        + "' of algorithm '" + canonicalAlg + "' to " + effectiveStatus
                        + "; promote another ACTIVE key of algorithm '" + canonicalAlg + "' to primary first");
            }
            if (effectivePrimary && effectiveStatus != KeyStatus.ACTIVE) {
                throw new IllegalKeyStateTransitionException("Cannot promote key '" + kid
                        + "' of algorithm '" + canonicalAlg + "' to primary while status is " + effectiveStatus
                        + "; key must be ACTIVE");
            }

            if (effectiveStatus != current.status() || effectivePrimary != current.primary()) {
                Timestamp nowTs = Timestamp.from(Instant.now());
                if (effectivePrimary && !current.primary()) {
                    this.jdbcOperations.update(this.clearPrimaryByAlgSql, nowTs, canonicalAlg);
                }
                this.jdbcOperations.update(this.updateStateByKidSql,
                        effectiveStatus.name(), effectivePrimary, nowTs, kid);
            }
            return readBackStateRequired(kid);
        }));
    }

    private DefaultCryptoKey readBackStateRequired(String kid) {
        List<StateRow> rows = this.jdbcOperations.query(
                this.selectStateByKidSql, STATE_ROW_MAPPER, kid);
        if (rows.isEmpty()) {
            throw new IllegalStateException("Persisted key disappeared immediately after write: kid=" + kid);
        }
        return toCryptoKey(rows.getFirst());
    }

    private static DefaultCryptoKey toCryptoKey(StateRow row) {
        return new DefaultCryptoKey(row.alg(), row.kid(), row.status(), row.primary());
    }

    private KeyEntry toKeyEntry(PersistedRow row) {
        byte[] unwrapped = this.keyProtector.unwrap(row.alg(), row.kid(), row.wrappedMaterial());
        return new KeyEntry(row.alg(), row.kid(), unwrapped, row.status(), row.primary());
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
}

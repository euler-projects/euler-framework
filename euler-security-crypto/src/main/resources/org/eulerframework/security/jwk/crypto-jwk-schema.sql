CREATE TABLE IF NOT EXISTS crypto_jwk (
    kid           VARCHAR(128) NOT NULL,
    iat           TIMESTAMP    NOT NULL,
    status        VARCHAR(16)  NOT NULL,
    data          TEXT         NOT NULL,
    fingerprint   BLOB         NOT NULL,
    created_date  TIMESTAMP    NOT NULL,
    modified_date TIMESTAMP    NOT NULL,
    PRIMARY KEY (kid)
);

CREATE INDEX idx_crypto_jwk_status ON crypto_jwk (status);

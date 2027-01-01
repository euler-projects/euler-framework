CREATE TABLE IF NOT EXISTS crypto_jwk (
    kid           VARCHAR(128) NOT NULL,
    kty           VARCHAR(16)  NOT NULL,
    alg           VARCHAR(64)  NOT NULL,
    key_use       VARCHAR(16)  NULL,
    iat           TIMESTAMP    NOT NULL,
    status        VARCHAR(32)  NOT NULL,
    jwk           TEXT         NULL,
    public_jwk    TEXT         NULL,
    fingerprint   BLOB         NOT NULL,
    created_date  TIMESTAMP    NOT NULL,
    modified_date TIMESTAMP    NOT NULL,
    PRIMARY KEY (kid)
);

CREATE INDEX idx_crypto_jwk_alg ON crypto_jwk (alg);
CREATE INDEX idx_crypto_jwk_status ON crypto_jwk (status);

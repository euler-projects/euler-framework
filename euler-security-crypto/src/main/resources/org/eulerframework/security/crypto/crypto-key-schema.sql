CREATE TABLE IF NOT EXISTS crypto_key (
    kid              VARCHAR(128) NOT NULL,
    alg              VARCHAR(64)  NOT NULL,
    status           VARCHAR(32)  NOT NULL,
    wrapped_material TEXT         NOT NULL,
    created_date     TIMESTAMP    NOT NULL,
    modified_date    TIMESTAMP    NOT NULL,
    PRIMARY KEY (kid)
);

CREATE INDEX idx_crypto_key_alg ON crypto_key (alg);

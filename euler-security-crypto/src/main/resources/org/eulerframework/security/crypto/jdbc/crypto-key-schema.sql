CREATE TABLE crypto_key (
    kid              VARCHAR(128) NOT NULL,
    alg              VARCHAR(64)  NOT NULL,
    status           VARCHAR(32)  NOT NULL,
    is_primary       BOOLEAN      NOT NULL,
    wrapped_material TEXT         NOT NULL,
    created_date     DATETIME(3)  NOT NULL,
    modified_date    DATETIME(3)  NOT NULL,
    PRIMARY KEY (kid)
);

CREATE INDEX idx_crypto_key_alg_primary ON crypto_key (alg, is_primary);

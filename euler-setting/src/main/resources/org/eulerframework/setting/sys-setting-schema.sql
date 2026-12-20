CREATE TABLE IF NOT EXISTS sys_setting (
    namespace     VARCHAR(128) NOT NULL,
    setting_key   VARCHAR(128) NOT NULL,
    setting_value TEXT         NOT NULL,
    created_date  TIMESTAMP    NOT NULL,
    modified_date TIMESTAMP    NOT NULL,
    PRIMARY KEY (namespace, setting_key)
);

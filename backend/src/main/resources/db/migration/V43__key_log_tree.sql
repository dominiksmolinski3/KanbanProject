ALTER TABLE key_log ADD COLUMN leaf_index bigint;

CREATE TABLE log_leaves (
    leaf_index bigint NOT NULL,
    leaf_hash  bytea  NOT NULL,
    PRIMARY KEY (leaf_index)
);

CREATE TABLE log_state (
    id        smallint NOT NULL,
    tree_size bigint   NOT NULL,
    PRIMARY KEY (id),
    CONSTRAINT ck_log_state_single_row CHECK (id = 1)
);

CREATE TABLE log_heads (
    tree_size        bigint       NOT NULL,
    root_hash        bytea        NOT NULL,
    signed_at        timestamp(6) WITH TIME ZONE NOT NULL,
    key_id           varchar(32)  NOT NULL,
    signature        bytea        NOT NULL,
    signature_ml_dsa bytea        NOT NULL,
    PRIMARY KEY (tree_size)
);

CREATE TABLE log_signing_keys (
    key_id            varchar(32)  NOT NULL,
    public_key        bytea        NOT NULL,
    public_key_ml_dsa bytea        NOT NULL,
    added_at          timestamp(6) WITH TIME ZONE NOT NULL,
    PRIMARY KEY (key_id)
);

WITH numbered AS (
    SELECT id, row_number() OVER (ORDER BY id) - 1 AS position FROM key_log
)
UPDATE key_log
SET leaf_index = numbered.position
FROM numbered
WHERE key_log.id = numbered.id;

INSERT INTO log_leaves (leaf_index, leaf_hash)
SELECT leaf_index,
       sha256('\x00'::bytea || convert_to('KanbanProject key log leaf v1', 'UTF8') || int4send(user_id) || entry_hash)
FROM key_log;

INSERT INTO log_state (id, tree_size) VALUES (1, (SELECT count(*) FROM key_log));

CREATE UNIQUE INDEX uk_key_log_leaf_index ON key_log (leaf_index);

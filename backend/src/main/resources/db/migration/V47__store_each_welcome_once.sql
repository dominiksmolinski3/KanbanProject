-- First, because it locks the table: a welcome stored by a running server after the copy below would be lost.
DROP INDEX idx_mls_welcomes_conversation;
CREATE INDEX idx_mls_welcomes_commit ON mls_welcomes (conversation_id, seq);

CREATE TABLE mls_welcome_bodies (
    conversation_id bigint NOT NULL,
    seq             bigint NOT NULL,
    body            bytea  NOT NULL,
    PRIMARY KEY (conversation_id, seq)
);

INSERT INTO mls_welcome_bodies (conversation_id, seq, body)
SELECT DISTINCT ON (conversation_id, seq) conversation_id, seq, body
FROM mls_welcomes
ORDER BY conversation_id, seq;

ALTER TABLE mls_welcome_bodies
    ADD CONSTRAINT fk_mls_welcome_bodies_conversation
        FOREIGN KEY (conversation_id) REFERENCES conversations (id) ON DELETE CASCADE;

ALTER TABLE mls_welcomes DROP COLUMN body;
ALTER TABLE mls_welcomes
    ADD CONSTRAINT fk_mls_welcomes_body
        FOREIGN KEY (conversation_id, seq) REFERENCES mls_welcome_bodies (conversation_id, seq) ON DELETE CASCADE;

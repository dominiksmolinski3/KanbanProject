CREATE TABLE history_backups (
    user_id    integer      NOT NULL,
    version    integer      NOT NULL,
    blob_name  varchar(255) NOT NULL,
    size_bytes bigint       NOT NULL,
    updated_at timestamp(6) WITH TIME ZONE NOT NULL,
    PRIMARY KEY (user_id),
    CONSTRAINT uk_history_backups_blob_name UNIQUE (blob_name)
);

ALTER TABLE history_backups
    ADD CONSTRAINT fk_history_backups_user FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE CASCADE;

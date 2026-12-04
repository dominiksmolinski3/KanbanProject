ALTER TABLE identity_pins
    ADD COLUMN evaluator_version varchar(16) NOT NULL DEFAULT 'v1';

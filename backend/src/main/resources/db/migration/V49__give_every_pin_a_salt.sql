ALTER TABLE identity_pins ADD COLUMN salt bytea;

-- v2 has not been released. A PIN set by a development build has no salt and must be set again.
DELETE FROM identity_pins WHERE evaluator_version = 'v2';

ALTER TABLE identity_pins
    ADD CONSTRAINT ck_identity_pins_salt CHECK (evaluator_version = 'v1' OR salt IS NOT NULL);

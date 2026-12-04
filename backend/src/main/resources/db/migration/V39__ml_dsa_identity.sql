ALTER TABLE identity_keys ADD COLUMN key_type varchar(16) NOT NULL DEFAULT 'ed25519';
ALTER TABLE identity_keys ADD COLUMN public_key_ml_dsa bytea;
ALTER TABLE identity_keys ADD COLUMN binding_signature bytea;
ALTER TABLE identity_keys ADD COLUMN binding_signature_ml_dsa bytea;
ALTER TABLE identity_keys ADD CONSTRAINT ck_identity_keys_hybrid CHECK (
    (key_type = 'ed25519' AND public_key_ml_dsa IS NULL AND binding_signature IS NULL
        AND binding_signature_ml_dsa IS NULL)
    OR (key_type = 'hybrid' AND public_key_ml_dsa IS NOT NULL AND binding_signature IS NOT NULL
        AND binding_signature_ml_dsa IS NOT NULL));

ALTER TABLE crypto_devices ADD COLUMN identity_signature_ml_dsa bytea;

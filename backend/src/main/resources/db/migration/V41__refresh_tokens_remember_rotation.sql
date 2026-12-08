ALTER TABLE refresh_tokens ADD COLUMN rotated boolean NOT NULL DEFAULT false;

UPDATE refresh_tokens spent
SET rotated = true
WHERE spent.revoked_at IS NOT NULL
  AND EXISTS (SELECT 1
              FROM refresh_tokens successor
              WHERE successor.chain_id = spent.chain_id
                AND successor.id <> spent.id
                AND successor.issued_at = spent.revoked_at);

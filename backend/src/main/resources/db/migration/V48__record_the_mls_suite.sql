-- 1 is the only suite any stored key package or group has used, and what a client that sends no suite means.
ALTER TABLE key_packages ADD COLUMN suite integer NOT NULL DEFAULT 1;
ALTER TABLE conversations ADD COLUMN suite integer NOT NULL DEFAULT 1;

CREATE INDEX idx_key_packages_device_suite_order ON key_packages (device_id, suite, id);
DROP INDEX idx_key_packages_device_order;

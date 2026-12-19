-- When the setup began: one that is not finished soon expires.
ALTER TABLE two_factor ADD COLUMN started_at timestamptz NOT NULL DEFAULT now();

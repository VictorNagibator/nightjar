-- Null until the user follows the link sent to their address. Accounts made before
-- count as confirmed: nobody could have confirmed them.
ALTER TABLE users ADD COLUMN email_verified_at timestamptz;
UPDATE users SET email_verified_at = created_at;

-- Links sent by email: one of each kind per user, a new one replacing the old. Only
-- the hash of a token is stored, so the table does not hand out working links.
CREATE TABLE email_tokens (
    user_id    bigint      NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    purpose    text        NOT NULL,
    token_hash bytea       NOT NULL UNIQUE,
    created_at timestamptz NOT NULL,
    expires_at timestamptz NOT NULL,

    PRIMARY KEY (user_id, purpose),
    CONSTRAINT ck_email_tokens_purpose CHECK (purpose IN ('VERIFY', 'RESET'))
);

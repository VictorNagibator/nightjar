-- A second factor at sign-in: codes from an authenticator app (TOTP, RFC 6238).
CREATE TABLE two_factor (
    user_id    bigint PRIMARY KEY REFERENCES users (id) ON DELETE CASCADE,
    -- In the clear: computing the codes takes the secret itself, not a hash.
    secret     bytea  NOT NULL,
    -- Null until the user proves with a code that the app has the secret.
    enabled_at timestamptz,
    -- The 30-second step of the last code accepted, so that no code works twice.
    last_step  bigint NOT NULL DEFAULT 0
);

-- For a lost phone; each works once. Only hashes are stored.
CREATE TABLE recovery_codes (
    user_id   bigint NOT NULL REFERENCES two_factor (user_id) ON DELETE CASCADE,
    code_hash bytea  NOT NULL,

    PRIMARY KEY (user_id, code_hash)
);

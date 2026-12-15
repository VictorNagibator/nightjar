-- Personal tokens for API clients, sent as "Authorization: Bearer ...". Only the hash
-- of a token is stored; the user sees the token once, when it is created.
CREATE TABLE api_tokens (
    id           bigint      GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    user_id      bigint      NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    name         text        NOT NULL,
    token_hash   bytea       NOT NULL UNIQUE,
    -- The last characters of the token, to tell tokens apart.
    hint         text        NOT NULL,
    created_at   timestamptz NOT NULL,
    -- Updated at most once a minute, not on every request.
    last_used_at timestamptz,

    CONSTRAINT ck_api_tokens_name CHECK (length(name) BETWEEN 1 AND 100)
);

CREATE INDEX ix_api_tokens_user ON api_tokens (user_id);

-- Registration attempts per client address, in fixed windows. Addresses are hashed.
CREATE TABLE registration_attempts (
    key_hash     bytea       PRIMARY KEY,
    attempts     integer     NOT NULL,
    window_start timestamptz NOT NULL,

    CONSTRAINT ck_registration_attempts_count CHECK (attempts > 0)
);

CREATE INDEX ix_registration_attempts_window ON registration_attempts (window_start);

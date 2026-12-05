CREATE TABLE telegram_links (
    user_id   bigint PRIMARY KEY REFERENCES users (id) ON DELETE CASCADE,
    chat_id   bigint      NOT NULL,
    linked_at timestamptz NOT NULL
);

CREATE INDEX ix_telegram_links_chat ON telegram_links (chat_id);

-- One pending token per user; only its hash is stored.
CREATE TABLE telegram_link_tokens (
    user_id    bigint PRIMARY KEY REFERENCES users (id) ON DELETE CASCADE,
    token_hash bytea       NOT NULL UNIQUE,
    expires_at timestamptz NOT NULL
);

CREATE TABLE notification_outbox (
    id              bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    user_id         bigint      NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    incident_id     bigint      NOT NULL REFERENCES incidents (id) ON DELETE CASCADE,
    type            text        NOT NULL,
    text            text        NOT NULL,
    status          text        NOT NULL DEFAULT 'PENDING',
    attempts        integer     NOT NULL DEFAULT 0,
    next_attempt_at timestamptz NOT NULL,
    created_at      timestamptz NOT NULL,
    sent_at         timestamptz,
    last_error      text,

    CONSTRAINT ck_outbox_type CHECK (type IN ('DOWN', 'RECOVERED')),
    CONSTRAINT ck_outbox_status CHECK (status IN ('PENDING', 'SENT', 'FAILED')),
    CONSTRAINT uq_outbox_incident_type UNIQUE (incident_id, type)
);

CREATE INDEX ix_outbox_due ON notification_outbox (next_attempt_at) WHERE status = 'PENDING';
CREATE INDEX ix_outbox_user ON notification_outbox (user_id);

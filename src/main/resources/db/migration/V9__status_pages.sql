-- A public page that shows the state of monitors that its owner picked. Anyone with
-- the address can see it, without signing in.
CREATE TABLE status_pages (
    id         bigint      GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    user_id    bigint      NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    slug       text        NOT NULL,
    title      text        NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),

    -- The last part of the page's address: lower-case letters, digits and inner hyphens.
    CONSTRAINT ck_status_pages_slug CHECK (slug ~ '^[a-z0-9]([a-z0-9-]{1,38}[a-z0-9])$'),
    CONSTRAINT ck_status_pages_title CHECK (length(title) BETWEEN 1 AND 100)
);

CREATE UNIQUE INDEX uq_status_pages_slug ON status_pages (slug);
CREATE INDEX ix_status_pages_user ON status_pages (user_id);

-- The monitors on a page. A monitor's address is hidden unless the owner shows it.
-- The page and the monitor must have the same owner; readers join on that too.
CREATE TABLE status_page_monitors (
    status_page_id bigint  NOT NULL REFERENCES status_pages (id) ON DELETE CASCADE,
    monitor_id     bigint  NOT NULL REFERENCES monitors (id) ON DELETE CASCADE,
    show_url       boolean NOT NULL DEFAULT false,

    PRIMARY KEY (status_page_id, monitor_id)
);

CREATE INDEX ix_status_page_monitors_monitor ON status_page_monitors (monitor_id);

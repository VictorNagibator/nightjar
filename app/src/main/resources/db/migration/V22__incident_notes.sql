-- What the owner of a monitor tells the visitors of status pages about an incident.
CREATE TABLE incident_notes (
    id          bigint      GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    incident_id bigint      NOT NULL REFERENCES incidents (id) ON DELETE CASCADE,
    text        text        NOT NULL,
    created_at  timestamptz NOT NULL,

    CONSTRAINT ck_incident_notes_text CHECK (char_length(text) BETWEEN 1 AND 1000)
);

CREATE INDEX ix_incident_notes_incident ON incident_notes (incident_id, id);

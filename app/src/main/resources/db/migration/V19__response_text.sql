-- Text that the body of the response must contain, and text that it must not contain;
-- null for none. A HEAD response has no body to search.
ALTER TABLE monitors
    ADD COLUMN expected_text  text,
    ADD COLUMN forbidden_text text,
    ADD CONSTRAINT ck_monitors_text
        CHECK ((expected_text IS NULL OR char_length(expected_text) BETWEEN 1 AND 200)
            AND (forbidden_text IS NULL OR char_length(forbidden_text) BETWEEN 1 AND 200)
            AND (method = 'GET' OR (expected_text IS NULL AND forbidden_text IS NULL)));

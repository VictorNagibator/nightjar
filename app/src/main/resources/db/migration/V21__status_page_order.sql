-- Where the owner puts the monitor on the page, from 0. Pages made so far listed their
-- monitors by name, and keep that order.
ALTER TABLE status_page_monitors ADD COLUMN position integer NOT NULL DEFAULT 0;

UPDATE status_page_monitors p
SET position = named.position
FROM (
    SELECT s.status_page_id, s.monitor_id,
           row_number() OVER (PARTITION BY s.status_page_id ORDER BY lower(m.name), m.id) - 1 AS position
    FROM status_page_monitors s
    JOIN monitors m ON m.id = s.monitor_id
) named
WHERE named.status_page_id = p.status_page_id AND named.monitor_id = p.monitor_id;

package dev.nightjar.incident;

import java.time.Instant;

/** @param resolution null while the incident is open, like {@code resolvedAt} */
record Incident(long id, Instant startedAt, Instant resolvedAt, Resolution resolution, String cause) {

	enum Resolution {

		RECOVERED,

		/** The monitor was paused, resumed or pointed elsewhere before it recovered. */
		CANCELLED

	}

}

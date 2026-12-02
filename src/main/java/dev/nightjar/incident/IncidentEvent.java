package dev.nightjar.incident;

import java.time.Instant;

import dev.nightjar.monitor.MonitorInfo;

/** Published in the transaction that opens or resolves the incident. */
public sealed interface IncidentEvent {

	long incidentId();

	MonitorInfo monitor();

	record Opened(long incidentId, MonitorInfo monitor, Instant startedAt, String cause) implements IncidentEvent {
	}

	/** Not published for incidents that end because their monitor was changed. */
	record Recovered(long incidentId, MonitorInfo monitor, Instant startedAt,
			Instant resolvedAt) implements IncidentEvent {
	}

}

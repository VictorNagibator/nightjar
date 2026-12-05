package dev.nightjar.stats;

import java.time.Instant;

/**
 * What happened to a monitor in one hour, or in its elapsed part for the current hour.
 * @param observedMs time covered by checks; pauses and the checker's own downtime are not
 * @param downMs observed time within incidents
 * @param avgLatencyMs null if no check got a response
 */
record HourlyStat(Instant hour, long observedMs, long downMs, int checks, int failedChecks, Integer avgLatencyMs,
		Integer p95LatencyMs) {

	/** Null if the monitor was not watched at all. */
	Double uptime() {
		return observedMs > 0 ? 1 - (double) downMs / observedMs : null;
	}

}

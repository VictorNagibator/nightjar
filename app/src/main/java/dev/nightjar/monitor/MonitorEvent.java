package dev.nightjar.monitor;

import java.time.Instant;

/** Published inside the transaction that changes the monitor, while its row is locked. */
public sealed interface MonitorEvent {

	MonitorInfo monitor();

	/** @param since time of the first failure, not of the one that confirmed the outage */
	record WentDown(MonitorInfo monitor, Instant since, String cause) implements MonitorEvent {
	}

	record Recovered(MonitorInfo monitor, Instant at) implements MonitorEvent {
	}

	/** Paused, resumed or pointed elsewhere: the previous state no longer applies. */
	record Restarted(MonitorInfo monitor, Instant at) implements MonitorEvent {
	}

	/**
	 * The certificate the site depends on expires within one of the warning thresholds.
	 * @param seenAt when the check that found it ran
	 */
	record CertificateExpiring(MonitorInfo monitor, TlsCertificate certificate, Instant seenAt)
			implements MonitorEvent {
	}

}

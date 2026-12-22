package dev.nightjar.monitor;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.TreeSet;

/**
 * A monitor as the pages show it.
 * @param certificate null unless the site answered over TLS
 * @param certificateExpiring whether its owner was warned that it expires soon
 * @param maintenanceUntil when the running maintenance ends, null if there is none
 */
record MonitorView(long id, String name, String url, CheckMethod method, int intervalSec, int timeoutMs,
		int expectedStatus, String expectedText, String forbiddenText, boolean enabled, String statusClass,
		String statusLabel, TlsCertificate certificate, boolean certificateExpiring, Instant maintenanceUntil) {

	/** Offered in the interval select; a monitor's own value is added if it is not among them. */
	private static final List<Integer> INTERVALS = List.of(60, 120, 300, 600, 900, 1800, 3600, 21600, 43200, 86400);

	static MonitorView from(Monitor monitor, Instant maintenanceUntil) {
		String statusClass;
		String statusLabel;
		if (!monitor.isEnabled()) {
			statusClass = "paused";
			statusLabel = "Paused";
		}
		else if (maintenanceUntil != null) {
			statusClass = "maintenance";
			statusLabel = "Maintenance";
		}
		else {
			statusClass = monitor.getStatus().name().toLowerCase(Locale.ROOT);
			statusLabel = switch (monitor.getStatus()) {
				case UP -> "Up";
				case DOWN -> "Down";
				case PENDING -> "Pending";
			};
		}
		return new MonitorView(monitor.getId(), monitor.getName(), monitor.getUrl(), monitor.getMethod(),
				monitor.getIntervalSec(), monitor.getTimeoutMs(), monitor.getExpectedStatus(),
				monitor.getExpectedText(), monitor.getForbiddenText(), monitor.isEnabled(),
				statusClass, statusLabel, monitor.getCertificate(), monitor.isCertificateExpiring(),
				maintenanceUntil);
	}

	/** A paused monitor is not checked either way. */
	public boolean underMaintenance() {
		return enabled && maintenanceUntil != null;
	}

	public String interval() {
		return formatInterval(intervalSec);
	}

	public List<IntervalOption> intervalChoices() {
		var choices = new TreeSet<>(INTERVALS);
		choices.add(intervalSec);
		return options(choices);
	}

	static List<IntervalOption> defaultIntervalChoices() {
		return options(INTERVALS);
	}

	private static List<IntervalOption> options(Collection<Integer> seconds) {
		return seconds.stream().map((value) -> new IntervalOption(value, formatInterval(value))).toList();
	}

	static String formatInterval(int seconds) {
		if (seconds % 3600 == 0) {
			return (seconds / 3600) + " h";
		}
		if (seconds % 60 == 0) {
			return (seconds / 60) + " min";
		}
		return seconds + " s";
	}

	record IntervalOption(int seconds, String label) {
	}

}

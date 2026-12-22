package dev.nightjar.statuspage;

import java.time.Instant;
import java.util.List;
import java.util.Locale;

import dev.nightjar.incident.IncidentNotes;
import dev.nightjar.monitor.MonitorState;
import dev.nightjar.stats.UptimeHistory;

/**
 * What a public status page shows: the page's title and, for each monitor, its name,
 * its address if the owner chose to show it, its state, its uptime by day and the
 * incidents that the owner wrote about. Nothing else about the owner or the monitors.
 */
record PublicStatus(String title, Instant updatedAt, String timeZone, String overallLevel, String overallText,
		int days, List<Service> services) {

	/** @param timeZone the owner's, in which the days start */
	static PublicStatus of(String title, Instant updatedAt, String timeZone, int days, List<Service> services) {
		String level;
		String text;
		if (services.isEmpty()) {
			level = "none";
			text = "No services are listed on this page yet.";
		}
		else if (services.stream().anyMatch((service) -> "down".equals(service.statusClass()))) {
			level = "critical";
			text = "Some services are down.";
		}
		else if (services.stream().anyMatch((service) -> "maintenance".equals(service.statusClass()))) {
			level = "warning";
			text = "Some services are under maintenance.";
		}
		else if (services.stream().noneMatch((service) -> "up".equals(service.statusClass()))) {
			// Paused, or added a moment ago: nothing is known about any of them.
			level = "none";
			text = "The state of the services is not known at the moment.";
		}
		else {
			level = "good";
			text = "All services are operating normally.";
		}
		return new PublicStatus(title, updatedAt, timeZone, level, text, days, services);
	}

	/** @param url null unless the owner chose to show it */
	record Service(String name, String url, String statusClass, String statusLabel, UptimeHistory.History history,
			List<IncidentNotes.Published> incidents) {

		static Service of(MonitorState monitor, boolean showUrl, UptimeHistory.History history,
				List<IncidentNotes.Published> incidents) {
			String statusClass;
			String statusLabel;
			if (!monitor.enabled()) {
				statusClass = "paused";
				statusLabel = "Not watched";
			}
			else if (monitor.maintenance()) {
				statusClass = "maintenance";
				statusLabel = "Maintenance";
			}
			else {
				statusClass = monitor.status().name().toLowerCase(Locale.ROOT);
				statusLabel = switch (monitor.status()) {
					case UP -> "Operational";
					case DOWN -> "Down";
					case PENDING -> "Checking";
				};
			}
			return new Service(monitor.name(), showUrl ? monitor.url() : null, statusClass, statusLabel, history,
					incidents);
		}

	}

}

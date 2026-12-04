package dev.nightjar.stats;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

/**
 * Uptime over the last 24 hours, 7, 30 and 90 days, each counted from the start of the
 * hour that began that long ago.
 */
record UptimeSummary(Period last24Hours, Period last7Days, Period last30Days, Period last90Days) {

	static final Duration LONGEST = Duration.ofDays(90);

	/** @param hours statistics covering at least the last 90 days */
	static UptimeSummary of(List<HourlyStat> hours, Instant now) {
		return new UptimeSummary(Period.of(hours, now, Duration.ofDays(1)), Period.of(hours, now, Duration.ofDays(7)),
				Period.of(hours, now, Duration.ofDays(30)), Period.of(hours, now, LONGEST));
	}

	/** @param uptime null if the monitor was not watched in the period */
	record Period(Double uptime, long observedSeconds, long downtimeSeconds) {

		static Period of(List<HourlyStat> hours, Instant now, Duration length) {
			Instant start = HourlyStats.startOfHour(now.minus(length));
			long observed = 0;
			long down = 0;
			for (HourlyStat hour : hours) {
				if (!hour.hour().isBefore(start)) {
					observed += hour.observedMs();
					down += hour.downMs();
				}
			}
			return new Period(observed > 0 ? 1 - (double) down / observed : null, observed / 1000, down / 1000);
		}

	}

}

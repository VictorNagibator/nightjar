package dev.nightjar.stats;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;

import org.springframework.stereotype.Component;

/** Uptime by day, for pages that show a monitor without its owner's other statistics. */
@Component
public class UptimeHistory {

	private final HourlyStats stats;

	private final Clock clock;

	UptimeHistory(HourlyStats stats, Clock clock) {
		this.stats = stats;
		this.clock = clock;
	}

	/**
	 * The monitor's uptime over the last {@code days} UTC days, today included, and over
	 * the whole of them. The caller decides who may see it.
	 */
	public History lastDays(long monitorId, int days) {
		Instant now = clock.instant();
		Instant first = now.truncatedTo(ChronoUnit.DAYS).minus(days - 1, ChronoUnit.DAYS);
		List<HourlyStat> hours = stats.find(monitorId, first, now);
		List<Day> result = new ArrayList<>(days);
		long observed = 0;
		long down = 0;
		int next = 0;
		for (int i = 0; i < days; i++) {
			Instant end = first.plus(i + 1, ChronoUnit.DAYS);
			long dayObserved = 0;
			long dayDown = 0;
			while (next < hours.size() && hours.get(next).hour().isBefore(end)) {
				dayObserved += hours.get(next).observedMs();
				dayDown += hours.get(next).downMs();
				next++;
			}
			result.add(new Day(first.plus(i, ChronoUnit.DAYS), dayObserved, dayDown));
			observed += dayObserved;
			down += dayDown;
		}
		return new History(result, observed > 0 ? 1 - (double) down / observed : null);
	}

	/** @param uptime null if the monitor was not watched at all in these days */
	public record History(List<Day> days, Double uptime) {

		public String uptimeText() {
			return StatsPages.percent(uptime);
		}

	}

	public record Day(Instant start, long observedMs, long downMs) {

		public String level() {
			return Level.of(observedMs, downMs);
		}

		public String summary() {
			if (observedMs == 0) {
				return "not watched";
			}
			return StatsPages.percent(1 - (double) downMs / observedMs) + ", "
					+ StatsPages.describeDowntime(Duration.ofMillis(downMs));
		}

	}

	/** How a period is coloured: good, warning or critical; none if it was not watched. */
	static final class Level {

		/** A period with at least this share of downtime is shown as critical. */
		static final double CRITICAL_SHARE = 0.05;

		private Level() {
		}

		static String of(long observedMs, long downMs) {
			if (observedMs == 0) {
				return "none";
			}
			if (downMs == 0) {
				return "good";
			}
			return (double) downMs / observedMs < CRITICAL_SHARE ? "warning" : "critical";
		}

	}

}

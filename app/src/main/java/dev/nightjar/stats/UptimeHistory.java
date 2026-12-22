package dev.nightjar.stats;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Component;

/** Uptime by day, for pages that show a monitor without its owner's other statistics. */
@Component
public class UptimeHistory {

	/** Monitors read at once: each has thousands of hours, held in memory until summed up. */
	private static final int BATCH = 50;

	private final HourlyStats stats;

	private final Clock clock;

	UptimeHistory(HourlyStats stats, Clock clock) {
		this.stats = stats;
		this.clock = clock;
	}

	/**
	 * The uptime of each monitor over the last {@code days} days in the given zone, today
	 * included, and over the whole of them. The caller decides who may see it.
	 */
	public Map<Long, History> lastDays(Collection<Long> monitorIds, int days, ZoneId zone) {
		Instant now = clock.instant();
		List<Instant> bounds = LocalDays.bounds(now, zone, days);
		Map<Long, History> histories = new HashMap<>();
		List<Long> ids = List.copyOf(monitorIds);
		for (int i = 0; i < ids.size(); i += BATCH) {
			stats.find(ids.subList(i, Math.min(i + BATCH, ids.size())), bounds.getFirst(), now)
				.forEach((id, hours) -> histories.put(id, history(hours, bounds)));
		}
		return histories;
	}

	private static History history(List<HourlyStat> hours, List<Instant> bounds) {
		List<List<HourlyStat>> grouped = LocalDays.group(hours, bounds);
		int days = grouped.size();
		List<Day> result = new ArrayList<>(days);
		long observed = 0;
		long down = 0;
		for (int i = 0; i < days; i++) {
			long dayObserved = 0;
			long dayDown = 0;
			for (HourlyStat hour : grouped.get(i)) {
				dayObserved += hour.observedMs();
				dayDown += hour.downMs();
			}
			result.add(new Day(bounds.get(i), dayObserved, dayDown));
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

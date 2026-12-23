package dev.nightjar.stats;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import dev.nightjar.monitor.Monitors;
import dev.nightjar.user.CurrentUser;
import dev.nightjar.user.UserTimeZones;
import dev.nightjar.web.PageController;

import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;

/** Fragments that the monitor pages load: uptime figures, the outage strip and charts. */
@PageController
class StatsPages {

	private final HourlyStats stats;

	private final Monitors monitors;

	private final CurrentUser currentUser;

	private final UserTimeZones timeZones;

	private final Clock clock;

	StatsPages(HourlyStats stats, Monitors monitors, CurrentUser currentUser, UserTimeZones timeZones, Clock clock) {
		this.stats = stats;
		this.monitors = monitors;
		this.currentUser = currentUser;
		this.timeZones = timeZones;
		this.clock = clock;
	}

	/** Out-of-band swaps for the uptime cells of the monitor list. */
	@GetMapping("/monitors/uptime-summary")
	String summary(@RequestParam(name = "id", defaultValue = "") List<Long> ids, Model model) {
		Instant now = clock.instant();
		List<Long> shown = ids.stream().distinct().limit(100).toList();
		monitors.requireOwned(currentUser.id(), shown);
		Map<Long, List<HourlyStat>> hours = stats.find(shown, now.minus(Duration.ofDays(30)), now);
		List<SummaryCells> cells = new ArrayList<>();
		for (long id : shown) {
			UptimeSummary summary = UptimeSummary.of(hours.get(id), now);
			cells.add(new SummaryCells(id, percent(summary.last24Hours().uptime()),
					percent(summary.last30Days().uptime())));
		}
		model.addAttribute("cells", cells);
		return "stats/uptime-summary";
	}

	@GetMapping("/monitors/{id}/stats-panel")
	String panel(@PathVariable long id, @RequestParam(defaultValue = "24h") String range, Model model) {
		monitors.requireOwned(currentUser.id(), id);
		Range selected = Range.parse(range);
		Instant now = clock.instant();
		List<HourlyStat> hours = stats.find(id, now.minus(UptimeSummary.LONGEST), now);
		model.addAttribute("monitorId", id);
		model.addAttribute("range", selected);
		model.addAttribute("ranges", Range.values());
		UptimeSummary summary = UptimeSummary.of(hours, now);
		model.addAttribute("tiles", List.of(Tile.of("Last 24 hours", summary.last24Hours()),
				Tile.of("Last 7 days", summary.last7Days()), Tile.of("Last 30 days", summary.last30Days()),
				Tile.of("Last 90 days", summary.last90Days())));
		model.addAttribute("buckets", buckets(hours, selected, now, timeZones.of(currentUser.id())));
		return "stats/panel";
	}

	/**
	 * Every bucket of the range, including those in which the monitor was not watched.
	 * Days are the user's, see {@link LocalDays}.
	 */
	static List<Bucket> buckets(List<HourlyStat> hours, Range range, Instant now, ZoneId zone) {
		List<Instant> bounds = new ArrayList<>(range.buckets + 1);
		if (range.daily) {
			bounds.addAll(LocalDays.bounds(now, zone, range.buckets));
		}
		else {
			Instant first = now.truncatedTo(ChronoUnit.HOURS).minus(range.buckets - 1, ChronoUnit.HOURS);
			for (int i = 0; i <= range.buckets; i++) {
				bounds.add(first.plus(i, ChronoUnit.HOURS));
			}
		}
		List<List<HourlyStat>> grouped = LocalDays.group(hours, bounds);
		List<Bucket> buckets = new ArrayList<>(range.buckets);
		for (int i = 0; i < range.buckets; i++) {
			buckets.add(Bucket.of(bounds.get(i), grouped.get(i)));
		}
		return buckets;
	}

	/** Shows a share as a percentage, rounded down so that any downtime keeps it below 100%. */
	static String percent(Double share) {
		if (share == null) {
			return "—";
		}
		if (share >= 1) {
			return "100%";
		}
		return BigDecimal.valueOf(share * 100).setScale(2, RoundingMode.FLOOR).toPlainString() + "%";
	}

	record SummaryCells(long id, String day, String month) {
	}

	record Tile(String label, String value, String detail) {

		static Tile of(String label, UptimeSummary.Period period) {
			String detail = (period.uptime() == null) ? "not watched yet"
					: describeDowntime(Duration.ofSeconds(period.downtimeSeconds()));
			return new Tile(label, percent(period.uptime()), detail);
		}

	}

	static String describeDowntime(Duration down) {
		if (down.isZero()) {
			return "no downtime";
		}
		if (down.toHours() > 0) {
			return "%dh %dm down".formatted(down.toHours(), down.toMinutesPart());
		}
		return down.toMinutes() > 0 ? "%dm %ds down".formatted(down.toMinutes(), down.toSecondsPart())
				: "%ds down".formatted(down.toSeconds());
	}

	enum Range {

		DAY("24h", "24 hours", 24, false), WEEK("7d", "7 days", 7 * 24, false), MONTH("30d", "30 days", 30, true),
		QUARTER("90d", "90 days", 90, true);

		final String code;

		final String label;

		final int buckets;

		final boolean daily;

		Range(String code, String label, int buckets, boolean daily) {
			this.code = code;
			this.label = label;
			this.buckets = buckets;
			this.daily = daily;
		}

		public String code() {
			return code;
		}

		public String label() {
			return label;
		}

		public boolean daily() {
			return daily;
		}

		static Range parse(String code) {
			for (Range range : values()) {
				if (range.code.equals(code)) {
					return range;
				}
			}
			return DAY;
		}

	}

	/**
	 * Hours or days. The p95 of a day is the highest p95 of its hours: percentiles of
	 * hours cannot be combined into a true one.
	 */
	record Bucket(Instant start, long observedMs, long downMs, int checks, int failedChecks, Integer avgLatencyMs,
			Integer p95LatencyMs) {

		static Bucket of(Instant start, List<HourlyStat> hours) {
			long observed = 0;
			long down = 0;
			int checks = 0;
			int failed = 0;
			long latencyTotal = 0;
			int responses = 0;
			Integer p95 = null;
			for (HourlyStat hour : hours) {
				observed += hour.observedMs();
				down += hour.downMs();
				checks += hour.checks();
				failed += hour.failedChecks();
				if (hour.avgLatencyMs() != null) {
					// Weighted by checks: hours with more responses count for more.
					int weight = Math.max(1, hour.checks() - hour.failedChecks());
					latencyTotal += (long) hour.avgLatencyMs() * weight;
					responses += weight;
				}
				if (hour.p95LatencyMs() != null && (p95 == null || hour.p95LatencyMs() > p95)) {
					p95 = hour.p95LatencyMs();
				}
			}
			return new Bucket(start, observed, down, checks, failed,
					responses > 0 ? Math.toIntExact(Math.round((double) latencyTotal / responses)) : null, p95);
		}

		public Double uptime() {
			return observedMs > 0 ? 1 - (double) downMs / observedMs : null;
		}

		public String uptimeText() {
			return percent(uptime());
		}

		/** good, warning or critical; none if the monitor was not watched. */
		public String level() {
			return UptimeHistory.Level.of(observedMs, downMs);
		}

		public String downtimeText() {
			return describeDowntime(Duration.ofMillis(downMs));
		}

	}

}

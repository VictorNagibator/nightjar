package dev.nightjar.stats;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

import dev.nightjar.monitor.Monitors;
import dev.nightjar.user.CurrentUser;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1/monitors/{id}")
class StatsController {

	static final Duration MAX_RANGE = Duration.ofDays(90);

	private final HourlyStats stats;

	private final Monitors monitors;

	private final CurrentUser currentUser;

	private final Clock clock;

	StatsController(HourlyStats stats, Monitors monitors, CurrentUser currentUser, Clock clock) {
		this.stats = stats;
		this.monitors = monitors;
		this.currentUser = currentUser;
		this.clock = clock;
	}

	/**
	 * Uptime over the last 24 hours, 7, 30 and 90 days, each counted from the start of the
	 * hour that began that long ago.
	 */
	@GetMapping("/uptime")
	Uptime uptime(@PathVariable long id) {
		monitors.requireOwned(currentUser.id(), id);
		Instant now = clock.instant();
		List<HourlyStat> hours = stats.find(id, now.minus(MAX_RANGE), now);
		return new Uptime(Period.of(hours, now, Duration.ofDays(1)), Period.of(hours, now, Duration.ofDays(7)),
				Period.of(hours, now, Duration.ofDays(30)), Period.of(hours, now, MAX_RANGE));
	}

	/**
	 * Hourly statistics, oldest first, for charts. {@code from} is rounded down to the
	 * start of its hour; by default the last 24 hours are returned.
	 */
	@GetMapping("/stats")
	HourlyPage hourly(@PathVariable long id, @RequestParam(required = false) Instant from,
			@RequestParam(required = false) Instant to) {
		monitors.requireOwned(currentUser.id(), id);
		Instant now = clock.instant();
		Instant end = (to == null || to.isAfter(now)) ? now : to;
		Instant start = (from != null) ? from : end.minus(Duration.ofDays(1));
		if (!start.isBefore(end)) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "from must be before to");
		}
		if (Duration.between(start, end).compareTo(MAX_RANGE) > 0) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The range must not exceed 90 days");
		}
		List<HourlyStat> hours = stats.find(id, start, now)
			.stream()
			.filter((hour) -> hour.hour().isBefore(end))
			.toList();
		return new HourlyPage(hours.stream().map(HourView::of).toList());
	}

	record HourlyPage(List<HourView> hours) {
	}

	record Uptime(Period last24Hours, Period last7Days, Period last30Days, Period last90Days) {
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

	record HourView(Instant hour, Double uptime, long observedSeconds, long downtimeSeconds, int checks,
			int failedChecks, Integer avgLatencyMs, Integer p95LatencyMs) {

		static HourView of(HourlyStat stat) {
			return new HourView(stat.hour(), stat.uptime(), stat.observedMs() / 1000, stat.downMs() / 1000,
					stat.checks(), stat.failedChecks(), stat.avgLatencyMs(), stat.p95LatencyMs());
		}

	}

}

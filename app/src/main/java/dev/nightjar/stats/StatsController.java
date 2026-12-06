package dev.nightjar.stats;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

import dev.nightjar.monitor.Monitors;
import dev.nightjar.user.CurrentUser;
import io.swagger.v3.oas.annotations.tags.Tag;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@Tag(name = "Statistics", description = "Uptime and response times")
@RequestMapping("/api/v1/monitors/{id}")
class StatsController {

	static final Duration MAX_RANGE = UptimeSummary.LONGEST;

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

	@GetMapping("/uptime")
	UptimeSummary uptime(@PathVariable long id) {
		monitors.requireOwned(currentUser.id(), id);
		Instant now = clock.instant();
		return UptimeSummary.of(stats.find(id, now.minus(UptimeSummary.LONGEST), now), now);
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

	record HourView(Instant hour, Double uptime, long observedSeconds, long downtimeSeconds, int checks,
			int failedChecks, Integer avgLatencyMs, Integer p95LatencyMs) {

		static HourView of(HourlyStat stat) {
			return new HourView(stat.hour(), stat.uptime(), stat.observedMs() / 1000, stat.downMs() / 1000,
					stat.checks(), stat.failedChecks(), stat.avgLatencyMs(), stat.p95LatencyMs());
		}

	}

}

package dev.nightjar.checker;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

import dev.nightjar.engine.CheckResult;
import dev.nightjar.monitor.Monitors;
import dev.nightjar.user.CurrentUser;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Tag(name = "Checks", description = "The results of each check")
class CheckHistoryController {

	private final CheckHistory history;

	private final Monitors monitors;

	private final CurrentUser currentUser;

	private final Clock clock;

	CheckHistoryController(CheckHistory history, Monitors monitors, CurrentUser currentUser, Clock clock) {
		this.history = history;
		this.monitors = monitors;
		this.currentUser = currentUser;
		this.clock = clock;
	}

	/**
	 * Pages by time rather than by offset: the history is long and grows while it is
	 * being read.
	 */
	@GetMapping("/api/v1/monitors/{id}/checks")
	CheckPage list(@PathVariable long id, @RequestParam(required = false) Instant before,
			@RequestParam(defaultValue = "50") @Min(1) @Max(500) int limit) {
		monitors.requireOwned(currentUser.id(), id);
		List<CheckResult> results = history.find(id, bounded(before), limit + 1);
		if (results.size() <= limit) {
			return new CheckPage(results, null);
		}
		List<CheckResult> page = results.subList(0, limit);
		return new CheckPage(page, page.getLast().checkedAt());
	}

	/** Keeps the value within the range that PostgreSQL can represent. */
	private Instant bounded(Instant before) {
		Instant latest = clock.instant().plus(Duration.ofDays(1));
		if (before == null || before.isAfter(latest)) {
			return latest;
		}
		return before.isBefore(Instant.EPOCH) ? Instant.EPOCH : before;
	}

	/** @param nextBefore the {@code before} of the next page, null on the last one */
	record CheckPage(List<CheckResult> checks, Instant nextBefore) {
	}

}

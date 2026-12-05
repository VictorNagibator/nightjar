package dev.nightjar.checker;

import java.time.Clock;
import java.time.Duration;

import dev.nightjar.engine.CheckResult;
import dev.nightjar.monitor.Monitors;
import dev.nightjar.user.CurrentUser;
import dev.nightjar.web.PageController;

import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;

@PageController
class CheckPages {

	private static final int SHOWN = 15;

	private final CheckHistory history;

	private final Monitors monitors;

	private final CurrentUser currentUser;

	private final Clock clock;

	CheckPages(CheckHistory history, Monitors monitors, CurrentUser currentUser, Clock clock) {
		this.history = history;
		this.monitors = monitors;
		this.currentUser = currentUser;
		this.clock = clock;
	}

	@GetMapping("/monitors/{id}/checks-panel")
	String panel(@PathVariable long id, Model model) {
		monitors.requireOwned(currentUser.id(), id);
		model.addAttribute("checks", history.find(id, clock.instant().plus(Duration.ofMinutes(1)), SHOWN)
			.stream()
			.map((result) -> new Row(result, result.success() ? "OK" : result.describeFailure()))
			.toList());
		return "checker/panel";
	}

	record Row(CheckResult result, String outcome) {
	}

}

package dev.nightjar.incident;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

import dev.nightjar.monitor.Monitors;
import dev.nightjar.user.CurrentUser;
import dev.nightjar.web.PageController;

import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;

@PageController
class IncidentPages {

	private static final int SHOWN = 10;

	private final Incidents incidents;

	private final Monitors monitors;

	private final CurrentUser currentUser;

	private final Clock clock;

	IncidentPages(Incidents incidents, Monitors monitors, CurrentUser currentUser, Clock clock) {
		this.incidents = incidents;
		this.monitors = monitors;
		this.currentUser = currentUser;
		this.clock = clock;
	}

	@GetMapping("/monitors/{id}/incidents-panel")
	String panel(@PathVariable long id, Model model) {
		monitors.requireOwned(currentUser.id(), id);
		Instant now = clock.instant();
		model.addAttribute("incidents",
				incidents.find(id, Long.MAX_VALUE, SHOWN).stream().map((incident) -> Row.of(incident, now)).toList());
		model.addAttribute("shown", SHOWN);
		return "incident/panel";
	}

	record Row(Instant startedAt, String duration, String outcome, String cause, boolean open) {

		static Row of(Incident incident, Instant now) {
			Instant end = (incident.resolvedAt() != null) ? incident.resolvedAt() : now;
			String outcome = switch (incident.resolution()) {
				case null -> "Ongoing";
				case RECOVERED -> "Recovered";
				case CANCELLED -> "Ended by a change to the monitor";
			};
			return new Row(incident.startedAt(), format(Duration.between(incident.startedAt(), end)), outcome,
					incident.cause(), incident.resolution() == null);
		}

		private static String format(Duration duration) {
			if (duration.toDays() > 0) {
				return "%dd %dh".formatted(duration.toDays(), duration.toHoursPart());
			}
			if (duration.toHours() > 0) {
				return "%dh %dm".formatted(duration.toHours(), duration.toMinutesPart());
			}
			return "%dm %ds".formatted(duration.toMinutes(), duration.toSecondsPart());
		}

	}

}

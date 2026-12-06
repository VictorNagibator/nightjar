package dev.nightjar.incident;

import java.util.List;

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
@Tag(name = "Incidents", description = "Outages, from the first failure to recovery")
class IncidentController {

	private final Incidents incidents;

	private final Monitors monitors;

	private final CurrentUser currentUser;

	IncidentController(Incidents incidents, Monitors monitors, CurrentUser currentUser) {
		this.incidents = incidents;
		this.monitors = monitors;
		this.currentUser = currentUser;
	}

	@GetMapping("/api/v1/monitors/{id}/incidents")
	IncidentPage list(@PathVariable long id, @RequestParam(defaultValue = "" + Long.MAX_VALUE) long before,
			@RequestParam(defaultValue = "50") @Min(1) @Max(500) int limit) {
		monitors.requireOwned(currentUser.id(), id);
		List<Incident> found = incidents.find(id, before, limit + 1);
		if (found.size() <= limit) {
			return new IncidentPage(found, null);
		}
		List<Incident> page = found.subList(0, limit);
		return new IncidentPage(page, page.getLast().id());
	}

	/** @param nextBefore the {@code before} of the next page, null on the last one */
	record IncidentPage(List<Incident> incidents, Long nextBefore) {
	}

}

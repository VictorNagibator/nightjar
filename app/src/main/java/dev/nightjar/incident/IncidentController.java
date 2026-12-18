package dev.nightjar.incident;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import dev.nightjar.incident.Incident.Resolution;
import dev.nightjar.incident.IncidentNotes.Note;
import dev.nightjar.monitor.Monitors;
import dev.nightjar.user.CurrentUser;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Tag(name = "Incidents", description = "Outages, from the first failure to recovery")
class IncidentController {

	private final Incidents incidents;

	private final IncidentNotes notes;

	private final Monitors monitors;

	private final CurrentUser currentUser;

	IncidentController(Incidents incidents, IncidentNotes notes, Monitors monitors, CurrentUser currentUser) {
		this.incidents = incidents;
		this.notes = notes;
		this.monitors = monitors;
		this.currentUser = currentUser;
	}

	@GetMapping("/api/v1/monitors/{id}/incidents")
	IncidentPage list(@PathVariable long id, @RequestParam(defaultValue = "" + Long.MAX_VALUE) long before,
			@RequestParam(defaultValue = "50") @Min(1) @Max(500) int limit) {
		monitors.requireOwned(currentUser.id(), id);
		List<Incident> found = incidents.find(id, before, limit + 1);
		boolean last = found.size() <= limit;
		List<Incident> page = last ? found : found.subList(0, limit);
		Map<Long, List<Note>> written = notes.find(page.stream().map(Incident::id).toList());
		return new IncidentPage(page.stream()
			.map((incident) -> IncidentResponse.of(incident, written.getOrDefault(incident.id(), List.of())))
			.toList(), last ? null : page.getLast().id());
	}

	/** Publishes an update about the incident on the status pages with the monitor. */
	@PostMapping("/api/v1/monitors/{id}/incidents/{incidentId}/notes")
	@ResponseStatus(HttpStatus.CREATED)
	Note addNote(@PathVariable long id, @PathVariable long incidentId, @Valid @RequestBody NoteRequest request) {
		monitors.requireOwned(currentUser.id(), id);
		return notes.add(id, incidentId, request.text());
	}

	@DeleteMapping("/api/v1/monitors/{id}/incidents/{incidentId}/notes/{noteId}")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void deleteNote(@PathVariable long id, @PathVariable long incidentId, @PathVariable long noteId) {
		monitors.requireOwned(currentUser.id(), id);
		notes.delete(id, incidentId, noteId);
	}

	/** @param nextBefore the {@code before} of the next page, null on the last one */
	record IncidentPage(List<IncidentResponse> incidents, Long nextBefore) {
	}

	/** @param notes what the owner published about it, newest first */
	record IncidentResponse(long id, Instant startedAt, Instant resolvedAt, Resolution resolution, String cause,
			List<Note> notes) {

		static IncidentResponse of(Incident incident, List<Note> notes) {
			return new IncidentResponse(incident.id(), incident.startedAt(), incident.resolvedAt(),
					incident.resolution(), incident.cause(), notes);
		}

	}

}

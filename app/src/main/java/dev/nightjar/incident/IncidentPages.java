package dev.nightjar.incident;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

import dev.nightjar.monitor.MonitorState;
import dev.nightjar.monitor.Monitors;
import dev.nightjar.user.CurrentUser;
import dev.nightjar.web.PageController;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;

import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;

@PageController
class IncidentPages {

	private static final int SHOWN = 10;

	private final Incidents incidents;

	private final IncidentNotes notes;

	private final Monitors monitors;

	private final CurrentUser currentUser;

	private final Clock clock;

	IncidentPages(Incidents incidents, IncidentNotes notes, Monitors monitors, CurrentUser currentUser, Clock clock) {
		this.incidents = incidents;
		this.notes = notes;
		this.monitors = monitors;
		this.currentUser = currentUser;
		this.clock = clock;
	}

	@GetMapping("/monitors/{id}/incidents-panel")
	String panel(@PathVariable long id, Model model) {
		monitors.requireOwned(currentUser.id(), id);
		Instant now = clock.instant();
		List<Incident> found = incidents.find(id, Long.MAX_VALUE, SHOWN);
		model.addAttribute("monitorId", id);
		model.addAttribute("incidents", found.stream().map((incident) -> Row.of(incident, now)).toList());
		model.addAttribute("notes", notes.find(found.stream().map(Incident::id).toList()));
		model.addAttribute("shown", SHOWN);
		return "incident/panel";
	}

	/** Apart from the panel, which reloads by itself and would drop what is being typed. */
	@GetMapping("/monitors/{id}/incidents/{incidentId}")
	String detail(@PathVariable long id, @PathVariable long incidentId, Model model) {
		show(id, incidentId, model);
		return "incident/detail";
	}

	@PostMapping("/monitors/{id}/incidents/{incidentId}/notes")
	String addNote(@PathVariable long id, @PathVariable long incidentId, @Valid @ModelAttribute("form") NoteRequest form,
			BindingResult binding, HttpServletResponse response, Model model) {
		monitors.requireOwned(currentUser.id(), id);
		if (binding.hasErrors()) {
			refuse(HttpStatus.UNPROCESSABLE_CONTENT, "Update: " + binding.getFieldErrors().getFirst().getDefaultMessage(),
					form, response, model);
		}
		else {
			try {
				notes.add(id, incidentId, form.text());
			}
			catch (ErrorResponseException ex) {
				if (ex.getStatusCode() != HttpStatus.CONFLICT) {
					throw ex;
				}
				refuse(ex.getStatusCode(), ex.getBody().getDetail(), form, response, model);
			}
		}
		show(id, incidentId, model);
		return "incident/detail :: notes";
	}

	@DeleteMapping("/monitors/{id}/incidents/{incidentId}/notes/{noteId}")
	String deleteNote(@PathVariable long id, @PathVariable long incidentId, @PathVariable long noteId, Model model) {
		monitors.requireOwned(currentUser.id(), id);
		try {
			notes.delete(id, incidentId, noteId);
		}
		catch (ErrorResponseException ex) {
			// Already deleted, such as in another tab: the list without it is the answer.
			if (ex.getStatusCode() != HttpStatus.NOT_FOUND) {
				throw ex;
			}
		}
		show(id, incidentId, model);
		return "incident/detail :: updates";
	}

	private void show(long id, long incidentId, Model model) {
		MonitorState monitor = monitors.findOwned(currentUser.id(), List.of(id))
			.stream()
			.findFirst()
			.orElseThrow(() -> new ErrorResponseException(HttpStatus.NOT_FOUND));
		Incident incident = incidents.find(id, incidentId)
			.orElseThrow(() -> new ErrorResponseException(HttpStatus.NOT_FOUND));
		model.addAttribute("monitor", monitor);
		model.addAttribute("incident", Row.of(incident, clock.instant()));
		model.addAttribute("notes", notes.find(List.of(incidentId)).getOrDefault(incidentId, List.of()));
	}

	/** Keeps what the user typed. */
	private static void refuse(HttpStatusCode status, String reason, NoteRequest form, HttpServletResponse response,
			Model model) {
		model.addAttribute("alert", reason);
		model.addAttribute("draft", form.text());
		response.setStatus(status.value());
	}

	record Row(long id, Instant startedAt, String duration, String outcome, String cause, boolean open) {

		static Row of(Incident incident, Instant now) {
			Instant end = (incident.resolvedAt() != null) ? incident.resolvedAt() : now;
			String outcome = switch (incident.resolution()) {
				case null -> "Ongoing";
				case RECOVERED -> "Recovered";
				case CANCELLED -> "Ended by a change to the monitor";
			};
			return new Row(incident.id(), incident.startedAt(), format(Duration.between(incident.startedAt(), end)), outcome,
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

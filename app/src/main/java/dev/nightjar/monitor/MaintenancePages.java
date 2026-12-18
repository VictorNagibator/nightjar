package dev.nightjar.monitor;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

import dev.nightjar.user.CurrentUser;
import dev.nightjar.user.UserTimeZones;
import dev.nightjar.web.Htmx;
import dev.nightjar.web.PageController;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;

/** Where users plan maintenance. The form takes times in the account's time zone. */
@PageController
class MaintenancePages {

	private static final String BASE = "/maintenance";

	private static final String FORM = "monitor/maintenance :: plan-form";

	private final MaintenanceWindows windows;

	private final Monitors monitors;

	private final CurrentUser currentUser;

	private final UserTimeZones timeZones;

	private final Clock clock;

	MaintenancePages(MaintenanceWindows windows, Monitors monitors, CurrentUser currentUser, UserTimeZones timeZones,
			Clock clock) {
		this.windows = windows;
		this.monitors = monitors;
		this.currentUser = currentUser;
		this.timeZones = timeZones;
		this.clock = clock;
	}

	@GetMapping(BASE)
	String list(Model model) {
		Instant now = clock.instant();
		model.addAttribute("windows",
				windows.list(currentUser.id()).stream().map((window) -> Row.of(window, now)).toList());
		model.addAttribute("monitors", monitors.findOwned(currentUser.id()));
		model.addAttribute("zone", timeZones.of(currentUser.id()).getId());
		return "monitor/maintenance";
	}

	/** Reloads the page on success, which lists the new window. */
	@PostMapping(BASE)
	String plan(@Valid @ModelAttribute("form") PlanForm form, BindingResult binding, HttpServletResponse response,
			Model model) {
		ZoneId zone = timeZones.of(currentUser.id());
		model.addAttribute("monitors", monitors.findOwned(currentUser.id()));
		model.addAttribute("zone", zone.getId());
		if (binding.hasErrors()) {
			Map<String, String> errors = new LinkedHashMap<>();
			binding.getFieldErrors()
				.forEach((error) -> errors.putIfAbsent(error.getField(),
						error.isBindingFailure() ? "not a date and time" : error.getDefaultMessage()));
			model.addAttribute("errors", errors);
			response.setStatus(HttpStatus.UNPROCESSABLE_CONTENT.value());
			return FORM;
		}
		try {
			windows.plan(currentUser.id(), form.title(), instant(form.startsAt(), zone), instant(form.endsAt(), zone),
					form.monitor());
			Htmx.redirect(response, BASE);
		}
		catch (MaintenanceException ex) {
			model.addAttribute("alert", ex.getBody().getDetail());
			response.setStatus(ex.getStatusCode().value());
		}
		return FORM;
	}

	@DeleteMapping(BASE + "/{id}")
	void end(@PathVariable long id, HttpServletResponse response) {
		windows.end(currentUser.id(), id);
		Htmx.redirect(response, BASE);
		response.setStatus(HttpStatus.NO_CONTENT.value());
	}

	private static Instant instant(LocalDateTime local, ZoneId zone) {
		return (local != null) ? local.atZone(zone).toInstant() : null;
	}

	/**
	 * @param startsAt null for now
	 * @param monitor the monitors to leave unchecked
	 */
	record PlanForm(@NotBlank @Size(max = 100) @Pattern(regexp = "\\P{Cntrl}*",
			message = "must not contain control characters") String title,
			@DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime startsAt,
			@NotNull @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime endsAt, Set<Long> monitor) {

		PlanForm {
			title = (title != null) ? title.strip() : null;
			monitor = (monitor != null)
					? monitor.stream().filter(Objects::nonNull).collect(Collectors.toUnmodifiableSet()) : Set.of();
		}

	}

	record Row(long id, String title, Instant startsAt, Instant endsAt, String monitors, String state,
			String statusClass) {

		static Row of(MaintenanceWindow window, Instant now) {
			String names = window.monitors()
				.stream()
				.map(MaintenanceWindow.Target::name)
				.collect(Collectors.joining(", "));
			String state = window.endedBy(now) ? "Over" : window.startedBy(now) ? "Running" : "Planned";
			String statusClass = switch (state) {
				case "Running" -> "maintenance";
				case "Planned" -> "pending";
				default -> "paused";
			};
			return new Row(window.id(), window.title(), window.startsAt(), window.endsAt(), names, state, statusClass);
		}

		public boolean running() {
			return "Running".equals(state);
		}

		public boolean over() {
			return "Over".equals(state);
		}

	}

}

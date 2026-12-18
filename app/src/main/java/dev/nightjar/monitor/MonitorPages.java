package dev.nightjar.monitor;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import dev.nightjar.user.CurrentUser;
import dev.nightjar.web.Htmx;
import dev.nightjar.web.PageController;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;

import org.springframework.http.HttpStatus;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;

/**
 * The monitor list and the page of one monitor. Statistics, incidents and checks on
 * these pages are fragments that their own modules render; htmx loads them by URL.
 */
@PageController
class MonitorPages {

	private final MonitorService service;

	private final MaintenanceWindows maintenance;

	private final CurrentUser currentUser;

	private final MonitorProperties properties;

	MonitorPages(MonitorService service, MaintenanceWindows maintenance, CurrentUser currentUser,
			MonitorProperties properties) {
		this.service = service;
		this.maintenance = maintenance;
		this.currentUser = currentUser;
		this.properties = properties;
	}

	@GetMapping("/")
	String list(Model model) {
		List<Monitor> found = service.list(currentUser.id(), 0, properties.maxPerUser()).getContent();
		Map<Long, Instant> running = maintenance.running(found.stream().map(Monitor::getId).toList());
		var monitors = found.stream()
			.map((monitor) -> MonitorView.from(monitor, running.get(monitor.getId())))
			.toList();
		model.addAttribute("monitors", monitors);
		model.addAttribute("limit", properties.maxPerUser());
		model.addAttribute("intervals", MonitorView.defaultIntervalChoices());
		return "monitor/list";
	}

	@PostMapping("/monitors")
	String create(@Valid @ModelAttribute("form") CreateMonitorRequest form, BindingResult binding,
			HttpServletResponse response, Model model) {
		model.addAttribute("intervals", MonitorView.defaultIntervalChoices());
		if (binding.hasErrors()) {
			return invalid(model, response, binding, "monitor/list :: create-form");
		}
		try {
			Monitor monitor = service.create(currentUser.id(), form.toSettings());
			Htmx.redirect(response, "/monitors/" + monitor.getId());
		}
		catch (MonitorLimitExceededException ex) {
			response.setStatus(HttpStatus.CONFLICT.value());
			model.addAttribute("alert", ex.getBody().getDetail());
		}
		return "monitor/list :: create-form";
	}

	@GetMapping("/monitors/{id}")
	String detail(@PathVariable long id, Model model) {
		model.addAttribute("monitor", view(id));
		model.addAttribute("methods", CheckMethod.values());
		return "monitor/detail";
	}

	/** Reloads the page on success: the status and the history start over. */
	@PostMapping("/monitors/{id}")
	String update(@PathVariable long id, @Valid @ModelAttribute("form") UpdateMonitorRequest form,
			BindingResult binding, HttpServletResponse response, Model model) {
		model.addAttribute("monitor", view(id));
		model.addAttribute("methods", CheckMethod.values());
		if (binding.hasErrors()) {
			return invalid(model, response, binding, "monitor/detail :: settings-form");
		}
		service.update(currentUser.id(), id, form.toSettings());
		Htmx.redirect(response, "/monitors/" + id);
		return "monitor/detail :: settings-form";
	}

	@PostMapping("/monitors/{id}/pause")
	void pause(@PathVariable long id, HttpServletResponse response) {
		service.setEnabled(currentUser.id(), id, false);
		reload(response, "/monitors/" + id);
	}

	@PostMapping("/monitors/{id}/resume")
	void resume(@PathVariable long id, HttpServletResponse response) {
		service.setEnabled(currentUser.id(), id, true);
		reload(response, "/monitors/" + id);
	}

	@DeleteMapping("/monitors/{id}")
	void delete(@PathVariable long id, HttpServletResponse response) {
		service.delete(currentUser.id(), id);
		reload(response, "/");
	}

	private MonitorView view(long id) {
		return MonitorView.from(service.get(currentUser.id(), id), maintenance.running(List.of(id)).get(id));
	}

	private static void reload(HttpServletResponse response, String url) {
		Htmx.redirect(response, url);
		response.setStatus(HttpStatus.NO_CONTENT.value());
	}

	private static String invalid(Model model, HttpServletResponse response, BindingResult binding, String view) {
		Map<String, String> errors = new LinkedHashMap<>();
		binding.getFieldErrors().forEach((error) -> errors.putIfAbsent(error.getField(), error.getDefaultMessage()));
		model.addAttribute("errors", errors);
		response.setStatus(HttpStatus.UNPROCESSABLE_CONTENT.value());
		return view;
	}

}

package dev.nightjar.statuspage;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import dev.nightjar.monitor.MonitorState;
import dev.nightjar.monitor.Monitors;
import dev.nightjar.user.CurrentUser;
import dev.nightjar.web.Htmx;
import dev.nightjar.web.PageController;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;

import org.springframework.http.HttpStatus;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;

/** Where the owner creates status pages and picks what they show. */
@PageController
class StatusPageSettings {

	private static final String BASE = "/status-pages";

	private final StatusPages pages;

	private final Monitors monitors;

	private final PublicStatusCache cache;

	private final CurrentUser currentUser;

	private final StatusPageProperties properties;

	StatusPageSettings(StatusPages pages, Monitors monitors, PublicStatusCache cache, CurrentUser currentUser,
			StatusPageProperties properties) {
		this.pages = pages;
		this.monitors = monitors;
		this.cache = cache;
		this.currentUser = currentUser;
		this.properties = properties;
	}

	@GetMapping(BASE)
	String list(Model model) {
		model.addAttribute("pages", pages.list(currentUser.id()));
		model.addAttribute("limit", properties.maxPerUser());
		return "statuspage/list";
	}

	@PostMapping(BASE)
	String create(@Valid @ModelAttribute("form") StatusPageForm form, BindingResult binding,
			HttpServletResponse response, Model model) {
		if (binding.hasErrors()) {
			return invalid(model, response, errors(binding), "statuspage/list :: create-form");
		}
		try {
			StatusPage page = pages.create(currentUser.id(), form.title(), form.slug());
			// Someone may have tried the address before the page was there.
			cache.evict(form.slug());
			Htmx.redirect(response, BASE + "/" + page.id());
		}
		catch (StatusPageException ex) {
			return refused(ex, model, response, "statuspage/list :: create-form");
		}
		return "statuspage/list :: create-form";
	}

	@GetMapping(BASE + "/{id}")
	String edit(@PathVariable long id, Model model) {
		StatusPage page = require(id);
		model.addAttribute("page", page);
		model.addAttribute("monitors", choices(pages.entries(id)));
		return "statuspage/edit";
	}

	/** Reloads the page on success, which shows the saved state. */
	@PostMapping(BASE + "/{id}")
	String update(@PathVariable long id, @Valid @ModelAttribute("form") StatusPageForm form, BindingResult binding,
			HttpServletResponse response, Model model) {
		StatusPage page = require(id);
		model.addAttribute("page", page);
		// Shows the choices as posted, should the form come back with errors.
		model.addAttribute("monitors", choices(form.monitor()
			.stream()
			.map((monitorId) -> new StatusPage.Entry(monitorId, form.showUrl().contains(monitorId)))
			.toList()));
		if (binding.hasErrors()) {
			return invalid(model, response, errors(binding), "statuspage/edit :: settings-form");
		}
		// Only the user's own monitors, in the order posted; any other id is dropped.
		Set<Long> owned = monitors.findOwned(currentUser.id(), form.monitor())
			.stream()
			.map(MonitorState::id)
			.collect(Collectors.toSet());
		List<StatusPage.Entry> entries = form.monitor()
			.stream()
			.filter(owned::contains)
			.map((monitorId) -> new StatusPage.Entry(monitorId, form.showUrl().contains(monitorId)))
			.toList();
		try {
			if (!pages.update(currentUser.id(), id, form.title(), form.slug(), entries)) {
				throw new ErrorResponseException(HttpStatus.NOT_FOUND);
			}
		}
		catch (StatusPageException ex) {
			return refused(ex, model, response, "statuspage/edit :: settings-form");
		}
		cache.evict(page.slug());
		cache.evict(form.slug());
		Htmx.redirect(response, BASE + "/" + id + "?saved");
		return "statuspage/edit :: settings-form";
	}

	@DeleteMapping(BASE + "/{id}")
	void delete(@PathVariable long id, HttpServletResponse response) {
		StatusPage page = require(id);
		pages.delete(currentUser.id(), id);
		cache.evict(page.slug());
		Htmx.redirect(response, BASE);
		response.setStatus(HttpStatus.NO_CONTENT.value());
	}

	private StatusPage require(long id) {
		return pages.find(currentUser.id(), id).orElseThrow(() -> new ErrorResponseException(HttpStatus.NOT_FOUND));
	}

	/**
	 * Each of the user's monitors, and whether and how the page shows it: those on the page
	 * first, in its order, then the others by name.
	 */
	private List<Choice> choices(List<StatusPage.Entry> entries) {
		Map<Long, MonitorState> remaining = new LinkedHashMap<>();
		monitors.findOwned(currentUser.id()).forEach((monitor) -> remaining.put(monitor.id(), monitor));
		List<Choice> choices = new ArrayList<>();
		for (StatusPage.Entry entry : entries) {
			MonitorState monitor = remaining.remove(entry.monitorId());
			if (monitor != null) {
				choices.add(new Choice(monitor, true, entry.showUrl()));
			}
		}
		remaining.values().forEach((monitor) -> choices.add(new Choice(monitor, false, false)));
		return choices;
	}

	private static Map<String, String> errors(BindingResult binding) {
		Map<String, String> errors = new LinkedHashMap<>();
		binding.getFieldErrors().forEach((error) -> errors.putIfAbsent(error.getField(), error.getDefaultMessage()));
		return errors;
	}

	private static String invalid(Model model, HttpServletResponse response, Map<String, String> errors, String view) {
		model.addAttribute("errors", errors);
		response.setStatus(HttpStatus.UNPROCESSABLE_CONTENT.value());
		return view;
	}

	private static String refused(StatusPageException ex, Model model, HttpServletResponse response, String view) {
		if (ex.field() != null) {
			return invalid(model, response, Map.of(ex.field(), ex.getMessage()), view);
		}
		model.addAttribute("alert", ex.getMessage());
		response.setStatus(HttpStatus.CONFLICT.value());
		return view;
	}

	record Choice(MonitorState monitor, boolean shown, boolean showUrl) {
	}

}

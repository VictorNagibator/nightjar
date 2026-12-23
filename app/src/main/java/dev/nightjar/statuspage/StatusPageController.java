package dev.nightjar.statuspage;

import java.net.URI;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import dev.nightjar.monitor.MonitorState;
import dev.nightjar.monitor.Monitors;
import dev.nightjar.user.CurrentUser;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@Tag(name = "Status pages", description = "Public pages that show the state of chosen monitors")
@RequestMapping("/api/v1/status-pages")
class StatusPageController {

	private final StatusPages pages;

	private final StatusPageEditor editor;

	private final Monitors monitors;

	private final CurrentUser currentUser;

	StatusPageController(StatusPages pages, StatusPageEditor editor, Monitors monitors, CurrentUser currentUser) {
		this.pages = pages;
		this.editor = editor;
		this.monitors = monitors;
		this.currentUser = currentUser;
	}

	@GetMapping
	List<StatusPageResponse> list() {
		return pages.list(currentUser.id()).stream().map(this::response).toList();
	}

	@GetMapping("/{id}")
	StatusPageResponse get(@PathVariable long id) {
		return response(require(id));
	}

	@PostMapping
	@ResponseStatus(HttpStatus.CREATED)
	ResponseEntity<StatusPageResponse> create(@Valid @RequestBody StatusPageRequest request) {
		List<StatusPage.Entry> entries = entries(request);
		StatusPage page = editor.create(currentUser.id(), request.title(), request.slug(), entries);
		return ResponseEntity.created(URI.create("/api/v1/status-pages/" + page.id())).body(response(page));
	}

	/** Replaces the settings and the monitors of the page. */
	@PutMapping("/{id}")
	StatusPageResponse update(@PathVariable long id, @Valid @RequestBody StatusPageRequest request) {
		if (!editor.update(require(id), request.title(), request.slug(), entries(request))) {
			throw new ErrorResponseException(HttpStatus.NOT_FOUND);
		}
		return get(id);
	}

	@DeleteMapping("/{id}")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void delete(@PathVariable long id) {
		editor.delete(require(id));
	}

	private StatusPage require(long id) {
		return pages.find(currentUser.id(), id).orElseThrow(() -> new ErrorResponseException(HttpStatus.NOT_FOUND));
	}

	/** Refuses other users' monitors, which look non-existent, and repeats. */
	private List<StatusPage.Entry> entries(StatusPageRequest request) {
		Set<Long> ids = request.monitors().stream().map(MonitorChoice::id).collect(Collectors.toSet());
		if (ids.size() < request.monitors().size()) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A monitor can be on the page only once");
		}
		if (monitors.findOwned(currentUser.id(), ids).size() < ids.size()) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Some of these monitors do not exist");
		}
		return request.monitors().stream().map((choice) -> new StatusPage.Entry(choice.id(), choice.showUrl())).toList();
	}

	private StatusPageResponse response(StatusPage page) {
		List<StatusPage.Entry> entries = pages.entries(page.id());
		Map<Long, MonitorState> owned = monitors
			.findOwned(page.userId(), entries.stream().map(StatusPage.Entry::monitorId).toList())
			.stream()
			.collect(Collectors.toMap(MonitorState::id, Function.identity()));
		return new StatusPageResponse(page.id(), page.title(), page.slug(), page.publicPath(), entries.stream()
			.filter((entry) -> owned.containsKey(entry.monitorId()))
			.map((entry) -> new ShownMonitor(entry.monitorId(), owned.get(entry.monitorId()).name(), entry.showUrl()))
			.toList());
	}

	/**
	 * @param slug the last part of the public address; letters are lower-cased
	 * @param monitors in the order in which the page shows them; none if left out
	 */
	record StatusPageRequest(@NotBlank @Size(max = 100) String title,
			@NotBlank @Pattern(regexp = StatusPageForm.SLUG, message = StatusPageForm.SLUG_RULE) String slug,
			@Size(max = 10_000) List<@NotNull @Valid MonitorChoice> monitors) {

		StatusPageRequest {
			title = (title != null) ? title.strip() : null;
			slug = (slug != null) ? slug.strip().toLowerCase(Locale.ROOT) : null;
			monitors = (monitors != null) ? monitors : List.of();
		}

	}

	/** @param showUrl whether visitors see the monitor's address; not unless asked for */
	record MonitorChoice(@NotNull Long id, Boolean showUrl) {

		MonitorChoice {
			showUrl = Boolean.TRUE.equals(showUrl);
		}

	}

	record StatusPageResponse(long id, String title, String slug, String publicPath, List<ShownMonitor> monitors) {
	}

	record ShownMonitor(long id, String name, boolean showUrl) {
	}

}

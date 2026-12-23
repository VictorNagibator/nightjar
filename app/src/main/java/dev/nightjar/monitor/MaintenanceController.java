package dev.nightjar.monitor;

import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.Set;

import dev.nightjar.user.CurrentUser;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Tag(name = "Maintenance", description = "Planned work, during which monitors are not checked")
@RequestMapping("/api/v1/maintenance")
class MaintenanceController {

	private final MaintenanceWindows windows;

	private final CurrentUser currentUser;

	MaintenanceController(MaintenanceWindows windows, CurrentUser currentUser) {
		this.windows = windows;
		this.currentUser = currentUser;
	}

	@GetMapping
	List<MaintenanceWindow> list() {
		return windows.list(currentUser.id());
	}

	@GetMapping("/{id}")
	MaintenanceWindow get(@PathVariable long id) {
		return windows.get(currentUser.id(), id);
	}

	@PostMapping
	@ResponseStatus(HttpStatus.CREATED)
	ResponseEntity<MaintenanceWindow> plan(@Valid @RequestBody PlanRequest request) {
		MaintenanceWindow window = windows.plan(currentUser.id(), request.title(), request.startsAt(),
				request.endsAt(), request.monitorIds());
		return ResponseEntity.created(URI.create("/api/v1/maintenance/" + window.id())).body(window);
	}

	/** Calls off a planned window, or ends a running one. */
	@DeleteMapping("/{id}")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void end(@PathVariable long id) {
		windows.end(currentUser.id(), id);
	}

	/** @param startsAt null for now */
	record PlanRequest(@NotBlank @Size(max = 100) @Pattern(regexp = "\\P{Cntrl}*",
			message = "must not contain control characters") String title, Instant startsAt, @NotNull Instant endsAt,
			@NotEmpty @Size(max = 10_000) Set<@NotNull Long> monitorIds) {
	}

}

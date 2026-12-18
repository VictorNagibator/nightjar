package dev.nightjar.monitor;

import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import dev.nightjar.user.CurrentUser;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;

import org.springframework.data.domain.Page;
import org.springframework.data.web.PagedModel;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Tag(name = "Monitors", description = "What to check, and how often")
@RequestMapping("/api/v1/monitors")
class MonitorController {

	private final MonitorService service;

	private final MaintenanceWindows maintenance;

	private final CurrentUser currentUser;

	MonitorController(MonitorService service, MaintenanceWindows maintenance, CurrentUser currentUser) {
		this.service = service;
		this.maintenance = maintenance;
		this.currentUser = currentUser;
	}

	@PostMapping
	@ResponseStatus(HttpStatus.CREATED)
	ResponseEntity<MonitorResponse> create(@Valid @RequestBody CreateMonitorRequest request) {
		Monitor monitor = service.create(currentUser.id(), request.toSettings());
		return ResponseEntity.created(URI.create("/api/v1/monitors/" + monitor.getId()))
			.body(response(monitor));
	}

	@GetMapping
	PagedModel<MonitorResponse> list(@RequestParam(defaultValue = "0") @Min(0) @Max(10_000) int page,
			@RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
		Page<Monitor> found = service.list(currentUser.id(), page, size);
		Map<Long, Instant> running = maintenance.running(found.map(Monitor::getId).getContent());
		return new PagedModel<>(
				found.map((monitor) -> MonitorResponse.from(monitor, running.get(monitor.getId()))));
	}

	@GetMapping("/{id}")
	MonitorResponse get(@PathVariable long id) {
		return response(service.get(currentUser.id(), id));
	}

	@PutMapping("/{id}")
	MonitorResponse update(@PathVariable long id, @Valid @RequestBody UpdateMonitorRequest request) {
		return response(service.update(currentUser.id(), id, request.toSettings()));
	}

	@DeleteMapping("/{id}")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	void delete(@PathVariable long id) {
		service.delete(currentUser.id(), id);
	}

	private MonitorResponse response(Monitor monitor) {
		return MonitorResponse.from(monitor, maintenance.running(List.of(monitor.getId())).get(monitor.getId()));
	}

}

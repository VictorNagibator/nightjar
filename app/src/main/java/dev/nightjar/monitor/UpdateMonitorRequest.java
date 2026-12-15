package dev.nightjar.monitor;

import dev.nightjar.web.HttpUrl;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * A full replacement. Nothing has a default here, so that an omitted field cannot, for
 * example, silently resume a paused monitor.
 */
record UpdateMonitorRequest(
		@NotBlank @Size(max = 100) @Pattern(regexp = "\\P{Cntrl}*",
				message = "must not contain control characters") String name,
		@NotNull @Size(max = 2048) @HttpUrl String url,
		@NotNull CheckMethod method,
		@NotNull @Min(60) @Max(86_400) Integer intervalSec,
		@NotNull @Min(1_000) @Max(30_000) Integer timeoutMs,
		@NotNull @Min(100) @Max(599) Integer expectedStatus,
		@NotNull Boolean enabled) {

	MonitorSettings toSettings() {
		return new MonitorSettings(name, url, method, intervalSec, timeoutMs, expectedStatus, enabled);
	}

}

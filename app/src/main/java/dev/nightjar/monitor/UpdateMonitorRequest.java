package dev.nightjar.monitor;

import dev.nightjar.web.HttpUrl;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * A full replacement. Nothing has a default here, so that an omitted field cannot, for
 * example, silently resume a paused monitor. The texts are optional: an omitted one is
 * no longer checked.
 */
record UpdateMonitorRequest(
		@NotBlank @Size(max = 100) @Pattern(regexp = "\\P{Cntrl}*",
				message = "must not contain control characters") String name,
		@NotNull @Size(max = 2048) @HttpUrl String url,
		@NotNull CheckMethod method,
		@NotNull @Min(60) @Max(86_400) Integer intervalSec,
		@NotNull @Min(1_000) @Max(30_000) Integer timeoutMs,
		@NotNull @Min(100) @Max(599) Integer expectedStatus,
		@Size(max = 200) @Pattern(regexp = "\\P{Cntrl}*",
				message = "must not contain control characters") String expectedText,
		@Size(max = 200) @Pattern(regexp = "\\P{Cntrl}*",
				message = "must not contain control characters") String forbiddenText,
		@NotNull Boolean enabled) {

	@AssertTrue(message = MonitorSettings.TEXTS_NEED_GET)
	boolean isTextCheckable() {
		return MonitorSettings.textsFit(method, expectedText, forbiddenText);
	}

	MonitorSettings toSettings() {
		return new MonitorSettings(name, url, method, intervalSec, timeoutMs, expectedStatus, expectedText,
				forbiddenText, enabled);
	}

}

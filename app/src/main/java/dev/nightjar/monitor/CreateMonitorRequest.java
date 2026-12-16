package dev.nightjar.monitor;

import dev.nightjar.web.HttpUrl;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** Only the name and URL are required; everything else has a default or is optional. */
record CreateMonitorRequest(
		@NotBlank @Size(max = 100) @Pattern(regexp = "\\P{Cntrl}*",
				message = "must not contain control characters") String name,
		@NotNull @Size(max = 2048) @HttpUrl String url,
		CheckMethod method,
		@Min(60) @Max(86_400) Integer intervalSec,
		@Min(1_000) @Max(30_000) Integer timeoutMs,
		@Min(100) @Max(599) Integer expectedStatus,
		@Size(max = 200) @Pattern(regexp = "\\P{Cntrl}*",
				message = "must not contain control characters") String expectedText,
		@Size(max = 200) @Pattern(regexp = "\\P{Cntrl}*",
				message = "must not contain control characters") String forbiddenText,
		Boolean enabled) {

	@AssertTrue(message = MonitorSettings.TEXTS_NEED_GET)
	boolean isTextCheckable() {
		return MonitorSettings.textsFit(method, expectedText, forbiddenText);
	}

	MonitorSettings toSettings() {
		return new MonitorSettings(name, url, method != null ? method : CheckMethod.GET,
				intervalSec != null ? intervalSec : 60, timeoutMs != null ? timeoutMs : 10_000,
				expectedStatus != null ? expectedStatus : 200, expectedText, forbiddenText, enabled == null || enabled);
	}

}

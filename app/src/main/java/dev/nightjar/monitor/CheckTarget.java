package dev.nightjar.monitor;

import java.util.Objects;

/**
 * What to check, as configured when the check was claimed.
 * @param expectedText text that the body must contain, or null
 * @param forbiddenText text that the body must not contain, or null
 */
public record CheckTarget(long monitorId, String url, CheckMethod method, int timeoutMs, int expectedStatus,
		String expectedText, String forbiddenText) {

	/** Whether this is still what the settings describe. */
	boolean describes(MonitorSettings settings) {
		return url.equals(settings.url()) && method == settings.method() && expectedStatus == settings.expectedStatus()
				&& Objects.equals(expectedText, settings.expectedText())
				&& Objects.equals(forbiddenText, settings.forbiddenText());
	}

}

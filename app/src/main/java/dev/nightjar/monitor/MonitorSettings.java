package dev.nightjar.monitor;

/**
 * The part of a monitor that its owner controls.
 * @param expectedText text that the body of the response must contain; null for none,
 * and so is a blank one
 * @param forbiddenText text that the body must not contain; null for none
 */
record MonitorSettings(String name, String url, CheckMethod method, int intervalSec, int timeoutMs,
		int expectedStatus, String expectedText, String forbiddenText, boolean enabled) {

	static final String TEXTS_NEED_GET = "A HEAD response has no body: choose GET to check its text.";

	MonitorSettings {
		expectedText = optional(expectedText);
		forbiddenText = optional(forbiddenText);
	}

	MonitorSettings withEnabled(boolean enabled) {
		return new MonitorSettings(name, url, method, intervalSec, timeoutMs, expectedStatus, expectedText,
				forbiddenText, enabled);
	}

	/** A text field left empty in a form means no text. */
	static String optional(String text) {
		return text == null || text.isBlank() ? null : text;
	}

	/** Whether the texts can be checked: a HEAD response has no body. */
	static boolean textsFit(CheckMethod method, String expectedText, String forbiddenText) {
		return method != CheckMethod.HEAD || (optional(expectedText) == null && optional(forbiddenText) == null);
	}

}

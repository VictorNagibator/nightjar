package dev.nightjar.engine;

import java.time.Instant;
import java.util.Objects;
import java.util.Set;

/**
 * What to check, as the monitor was configured when it was claimed.
 * @param method GET or HEAD
 * @param timeoutMs how long to wait for the response headers
 * @param expectedText text that the body of the response must contain, or null; only
 * with GET, as HEAD has no body
 * @param forbiddenText text that the body must not contain, such as an error message
 * that comes with status 200, or null
 * @param deadline when the check is no longer worth starting, as a newer one will be
 * due soon; null for no deadline
 */
public record CheckRequest(long monitorId, String url, String method, int timeoutMs, int expectedStatus,
		String expectedText, String forbiddenText, Instant deadline) {

	private static final Set<String> METHODS = Set.of("GET", "HEAD");

	/** The longest timeout a check may have. */
	public static final int MAX_TIMEOUT_MS = 30_000;

	/** How much of the body is searched for text: the start of a page, where it usually is. */
	public static final int MAX_BODY_BYTES = 1024 * 1024;

	public CheckRequest {
		Objects.requireNonNull(url, "url");
		if (!METHODS.contains(method)) {
			throw new IllegalArgumentException("Unsupported method: " + method);
		}
		if (timeoutMs <= 0 || timeoutMs > MAX_TIMEOUT_MS) {
			throw new IllegalArgumentException("Timeout out of range: " + timeoutMs);
		}
		// The parameters: the fields are not set yet.
		if ((expectedText != null || forbiddenText != null) && method.equals("HEAD")) {
			throw new IllegalArgumentException("A HEAD response has no body to search");
		}
	}

	public CheckRequest(long monitorId, String url, String method, int timeoutMs, int expectedStatus) {
		this(monitorId, url, method, timeoutMs, expectedStatus, null);
	}

	public CheckRequest(long monitorId, String url, String method, int timeoutMs, int expectedStatus,
			Instant deadline) {
		this(monitorId, url, method, timeoutMs, expectedStatus, null, null, deadline);
	}

	/** Whether the check has to look at the body, not only at the status. */
	boolean readsBody() {
		return expectedText != null || forbiddenText != null;
	}

	boolean expired(Instant now) {
		return deadline != null && now.isAfter(deadline);
	}

}

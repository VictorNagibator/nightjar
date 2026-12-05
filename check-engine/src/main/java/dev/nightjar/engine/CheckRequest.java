package dev.nightjar.engine;

import java.time.Instant;
import java.util.Objects;
import java.util.Set;

/**
 * What to check, as the monitor was configured when it was claimed.
 * @param method GET or HEAD
 * @param timeoutMs how long to wait for the response headers
 * @param deadline when the check is no longer worth starting, as a newer one will be
 * due soon; null for no deadline
 */
public record CheckRequest(long monitorId, String url, String method, int timeoutMs, int expectedStatus,
		Instant deadline) {

	private static final Set<String> METHODS = Set.of("GET", "HEAD");

	/** The longest timeout a check may have. */
	public static final int MAX_TIMEOUT_MS = 30_000;

	public CheckRequest {
		Objects.requireNonNull(url, "url");
		if (!METHODS.contains(method)) {
			throw new IllegalArgumentException("Unsupported method: " + method);
		}
		if (timeoutMs <= 0 || timeoutMs > MAX_TIMEOUT_MS) {
			throw new IllegalArgumentException("Timeout out of range: " + timeoutMs);
		}
	}

	public CheckRequest(long monitorId, String url, String method, int timeoutMs, int expectedStatus) {
		this(monitorId, url, method, timeoutMs, expectedStatus, null);
	}

	boolean expired(Instant now) {
		return deadline != null && now.isAfter(deadline);
	}

}

package dev.nightjar.monitor;

/** What to check, as configured when the check was claimed. */
public record CheckTarget(long monitorId, String url, CheckMethod method, int timeoutMs, int expectedStatus) {
}

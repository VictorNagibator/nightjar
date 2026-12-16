package dev.nightjar.monitor;

/** The part of a monitor that its owner controls. */
record MonitorSettings(String name, String url, CheckMethod method, int intervalSec, int timeoutMs,
		int expectedStatus, boolean enabled) {

	MonitorSettings withEnabled(boolean enabled) {
		return new MonitorSettings(name, url, method, intervalSec, timeoutMs, expectedStatus, enabled);
	}

}

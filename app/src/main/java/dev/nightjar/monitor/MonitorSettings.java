package dev.nightjar.monitor;

/** The part of a monitor that its owner controls. */
record MonitorSettings(String name, String url, CheckMethod method, int intervalSec, int timeoutMs,
		int expectedStatus, boolean enabled) {
}

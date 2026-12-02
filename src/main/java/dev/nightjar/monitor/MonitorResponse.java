package dev.nightjar.monitor;

import java.time.Instant;

record MonitorResponse(long id, String name, String url, CheckMethod method, int intervalSec, int timeoutMs,
		int expectedStatus, boolean enabled, MonitorStatus status, Instant nextCheckAt, Instant createdAt,
		Instant updatedAt) {

	static MonitorResponse from(Monitor monitor) {
		return new MonitorResponse(monitor.getId(), monitor.getName(), monitor.getUrl(), monitor.getMethod(),
				monitor.getIntervalSec(), monitor.getTimeoutMs(), monitor.getExpectedStatus(), monitor.isEnabled(),
				monitor.getStatus(), monitor.getNextCheckAt(), monitor.getCreatedAt(), monitor.getUpdatedAt());
	}

}

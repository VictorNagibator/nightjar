package dev.nightjar.monitor;

import java.time.Instant;

/**
 * @param expectedText text that the response must contain, null for none
 * @param forbiddenText text that the response must not contain, null for none
 * @param certificate of the site's latest answer, null unless it came over TLS
 */
record MonitorResponse(long id, String name, String url, CheckMethod method, int intervalSec, int timeoutMs,
		int expectedStatus, String expectedText, String forbiddenText, boolean enabled, MonitorStatus status, TlsCertificate certificate, Instant nextCheckAt,
		Instant createdAt, Instant updatedAt) {

	static MonitorResponse from(Monitor monitor) {
		return new MonitorResponse(monitor.getId(), monitor.getName(), monitor.getUrl(), monitor.getMethod(),
				monitor.getIntervalSec(), monitor.getTimeoutMs(), monitor.getExpectedStatus(),
				monitor.getExpectedText(), monitor.getForbiddenText(), monitor.isEnabled(),
				monitor.getStatus(), monitor.getCertificate(), monitor.getNextCheckAt(), monitor.getCreatedAt(),
				monitor.getUpdatedAt());
	}

}

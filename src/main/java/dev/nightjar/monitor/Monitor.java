package dev.nightjar.monitor;

import java.time.Instant;

import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "monitors")
class Monitor {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	private long userId;

	private String name;

	private String url;

	@Enumerated(EnumType.STRING)
	private CheckMethod method;

	private int intervalSec;

	private int timeoutMs;

	private int expectedStatus;

	private boolean enabled;

	@Enumerated(EnumType.STRING)
	private MonitorStatus status;

	private int consecutiveFailures;

	private Instant nextCheckAt;

	private Instant createdAt;

	private Instant updatedAt;

	protected Monitor() {
	}

	Monitor(long userId, MonitorSettings settings, Instant now) {
		this.userId = userId;
		this.createdAt = now;
		apply(settings, now);
		restart(now);
	}

	/**
	 * Replaces the settings. Earlier results say nothing about a different target, and
	 * are stale after a pause, so in both cases the monitor starts over as pending.
	 */
	void update(MonitorSettings settings, Instant now) {
		boolean targetChanged = !url.equals(settings.url()) || method != settings.method()
				|| expectedStatus != settings.expectedStatus();
		boolean resumed = !enabled && settings.enabled();
		boolean intervalChanged = intervalSec != settings.intervalSec();

		apply(settings, now);

		if (targetChanged || resumed) {
			restart(now);
		}
		else if (intervalChanged) {
			// A shorter interval must not wait for a check planned with the longer one.
			Instant latest = now.plusSeconds(intervalSec);
			if (nextCheckAt.isAfter(latest)) {
				nextCheckAt = latest;
			}
		}
	}

	private void apply(MonitorSettings settings, Instant now) {
		this.name = settings.name();
		this.url = settings.url();
		this.method = settings.method();
		this.intervalSec = settings.intervalSec();
		this.timeoutMs = settings.timeoutMs();
		this.expectedStatus = settings.expectedStatus();
		this.enabled = settings.enabled();
		this.updatedAt = now;
	}

	private void restart(Instant now) {
		this.status = MonitorStatus.PENDING;
		this.consecutiveFailures = 0;
		this.nextCheckAt = now;
	}

	Long getId() {
		return id;
	}

	String getName() {
		return name;
	}

	String getUrl() {
		return url;
	}

	CheckMethod getMethod() {
		return method;
	}

	int getIntervalSec() {
		return intervalSec;
	}

	int getTimeoutMs() {
		return timeoutMs;
	}

	int getExpectedStatus() {
		return expectedStatus;
	}

	boolean isEnabled() {
		return enabled;
	}

	MonitorStatus getStatus() {
		return status;
	}

	Instant getNextCheckAt() {
		return nextCheckAt;
	}

	Instant getCreatedAt() {
		return createdAt;
	}

	Instant getUpdatedAt() {
		return updatedAt;
	}

}

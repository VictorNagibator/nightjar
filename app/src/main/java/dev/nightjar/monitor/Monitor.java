package dev.nightjar.monitor;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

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

	/** A single failure is often a network hiccup, so several in a row are required. */
	static final int FAILURES_UNTIL_DOWN = 3;

	/** How soon to check again while an outage is suspected but not confirmed. */
	static final Duration RECHECK_DELAY = Duration.ofSeconds(15);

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

	private Instant failingSince;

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
	Optional<MonitorEvent> update(MonitorSettings settings, Instant now) {
		boolean targetChanged = !url.equals(settings.url()) || method != settings.method()
				|| expectedStatus != settings.expectedStatus();
		boolean pausedOrResumed = enabled != settings.enabled();
		boolean intervalChanged = intervalSec != settings.intervalSec();

		apply(settings, now);

		if (targetChanged || pausedOrResumed) {
			restart(now);
			return Optional.of(new MonitorEvent.Restarted(info(), now));
		}
		if (intervalChanged) {
			// A shorter interval must not wait for a check planned with the longer one.
			Instant latest = now.plusSeconds(intervalSec);
			if (nextCheckAt.isAfter(latest)) {
				nextCheckAt = latest;
			}
		}
		return Optional.empty();
	}

	/** Whether the monitor still checks what the target describes. */
	boolean matches(CheckTarget target) {
		return enabled && url.equals(target.url()) && method == target.method()
				&& expectedStatus == target.expectedStatus();
	}

	/** Returns an event only if the monitor went down or recovered. */
	Optional<MonitorEvent> recordCheck(CheckOutcome outcome, Instant now) {
		if (outcome.success()) {
			boolean recovered = status == MonitorStatus.DOWN;
			status = MonitorStatus.UP;
			consecutiveFailures = 0;
			failingSince = null;
			return recovered ? Optional.of(new MonitorEvent.Recovered(info(), outcome.checkedAt()))
					: Optional.empty();
		}

		consecutiveFailures++;
		if (failingSince == null) {
			failingSince = outcome.checkedAt();
		}
		if (status == MonitorStatus.DOWN) {
			return Optional.empty();
		}
		if (consecutiveFailures >= FAILURES_UNTIL_DOWN) {
			status = MonitorStatus.DOWN;
			return Optional.of(new MonitorEvent.WentDown(info(), failingSince, outcome.failure()));
		}
		Instant recheckAt = now.plus(RECHECK_DELAY);
		if (nextCheckAt.isAfter(recheckAt)) {
			nextCheckAt = recheckAt;
		}
		return Optional.empty();
	}

	private MonitorInfo info() {
		return new MonitorInfo(id, userId, name, url);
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
		this.failingSince = null;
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

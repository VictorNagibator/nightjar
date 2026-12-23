package dev.nightjar.monitor;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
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

	/** How soon to check again while the monitor is down, to notice its recovery in time. */
	static final Duration DOWN_DELAY = Duration.ofMinutes(1);

	/**
	 * How soon a check that brings no result is made again. A claim schedules the next check
	 * no later than this; the result then puts it off to the end of the interval.
	 */
	static final Duration RETRY_DELAY = Duration.ofMinutes(5);

	/** How many days before a certificate expires its owner is warned, latest last. */
	static final List<Integer> CERTIFICATE_WARNINGS = List.of(14, 3);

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

	private String expectedText;

	private String forbiddenText;

	private boolean enabled;

	@Enumerated(EnumType.STRING)
	private MonitorStatus status;

	private int consecutiveFailures;

	private Instant failingSince;

	private String certificateHost;

	private Instant certificateExpiresAt;

	/** The latest warning sent about a certificate of this address, in days ahead; null if none. */
	private Integer certificateWarnedDays;

	/** The certificate that the warning was about, which may not be the current one. */
	private String certificateWarnedHost;

	private Instant certificateWarnedExpiresAt;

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
		boolean targetChanged = !target().describes(settings);
		boolean pausedOrResumed = enabled != settings.enabled();
		boolean intervalChanged = intervalSec != settings.intervalSec();
		if (!url.equals(settings.url())) {
			// Another address may well have another certificate, or none.
			forgetCertificate();
		}

		apply(settings, now);

		if (targetChanged || pausedOrResumed) {
			restart(now);
			return Optional.of(new MonitorEvent.Restarted(info(), now));
		}
		if (intervalChanged) {
			// A shorter interval must not wait for a check planned with the longer one.
			checkBy(now.plusSeconds(intervalSec));
		}
		return Optional.empty();
	}

	/** Whether the monitor still checks what the target describes. */
	boolean matches(CheckTarget target) {
		return enabled && target.describes(settings());
	}

	/**
	 * Drops an unconfirmed outage that began before maintenance ended: the checks after it
	 * must confirm one by themselves, or the outage would span the planned work. One
	 * confirmed before the maintenance goes on.
	 */
	void forgetFailuresBefore(Instant maintenanceEnd) {
		if (status != MonitorStatus.DOWN && failingSince != null && failingSince.isBefore(maintenanceEnd)) {
			consecutiveFailures = 0;
			failingSince = null;
		}
	}

	/**
	 * Makes up for a check whose result is dropped because it ran during maintenance: the
	 * next one may be a whole interval away. Maintenance that is already over means that
	 * the checker's clock is behind, and checking at once could repeat that in a tight loop.
	 */
	void checkAfterMaintenance(Instant maintenanceEnd, Instant now) {
		checkBy(maintenanceEnd.isAfter(now) ? maintenanceEnd : now.plus(RECHECK_DELAY));
	}

	/**
	 * Returns an event if the monitor went down or recovered, and one if its certificate
	 * has come close enough to expiring to warn about it.
	 */
	List<MonitorEvent> recordCheck(CheckOutcome outcome, Instant now) {
		List<MonitorEvent> events = new ArrayList<>(2);
		if (Duration.ofSeconds(intervalSec).compareTo(RETRY_DELAY) > 0) {
			nextCheckAt = outcome.checkedAt().plusSeconds(intervalSec);
		}
		recordStatus(outcome, now).ifPresent(events::add);
		recordCertificate(outcome).ifPresent(events::add);
		return events;
	}

	private Optional<MonitorEvent> recordStatus(CheckOutcome outcome, Instant now) {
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
			checkBy(now.plus(DOWN_DELAY));
			return Optional.empty();
		}
		if (consecutiveFailures >= FAILURES_UNTIL_DOWN) {
			status = MonitorStatus.DOWN;
			checkBy(now.plus(DOWN_DELAY));
			return Optional.of(new MonitorEvent.WentDown(info(), failingSince, outcome.failure()));
		}
		checkBy(now.plus(RECHECK_DELAY));
		return Optional.empty();
	}

	/** Brings the next check forward, never back. */
	void checkBy(Instant latest) {
		if (nextCheckAt.isAfter(latest)) {
			nextCheckAt = latest;
		}
	}

	/**
	 * Keeps the certificate of the latest answer, and warns once at each threshold it
	 * crosses. A renewed certificate is a new one: it gets its own warnings, but only once
	 * the one warned about has expired. Until then the owner knows, and servers that share
	 * an address and were not all renewed would repeat the warning with every other check.
	 * A check that got no answer says nothing about the certificate.
	 */
	private Optional<MonitorEvent> recordCertificate(CheckOutcome outcome) {
		if (!outcome.answered()) {
			return Optional.empty();
		}
		TlsCertificate seen = outcome.certificate();
		if (seen == null) {
			forgetCertificate();
			return Optional.empty();
		}
		certificateHost = seen.host();
		certificateExpiresAt = seen.expiresAt();
		Duration left = Duration.between(outcome.checkedAt(), seen.expiresAt());
		Integer due = null;
		for (int days : CERTIFICATE_WARNINGS) {
			if (left.compareTo(Duration.ofDays(days)) <= 0) {
				due = days;
			}
		}
		if (due == null || knowsOf(seen, due, outcome.checkedAt())) {
			return Optional.empty();
		}
		certificateWarnedDays = due;
		certificateWarnedHost = seen.host();
		certificateWarnedExpiresAt = seen.expiresAt();
		return Optional.of(new MonitorEvent.CertificateExpiring(info(), seen, outcome.checkedAt()));
	}

	/** Whether the owner was warned at this threshold, about this certificate or its predecessor. */
	private boolean knowsOf(TlsCertificate seen, int due, Instant now) {
		return certificateWarnedDays != null && certificateWarnedDays <= due
				&& seen.host().equals(certificateWarnedHost)
				&& (seen.expiresAt().equals(certificateWarnedExpiresAt) || certificateWarnedExpiresAt.isAfter(now));
	}

	private void forgetCertificate() {
		certificateHost = null;
		certificateExpiresAt = null;
		certificateWarnedDays = null;
		certificateWarnedHost = null;
		certificateWarnedExpiresAt = null;
	}

	MonitorSettings settings() {
		return new MonitorSettings(name, url, method, intervalSec, timeoutMs, expectedStatus, expectedText,
				forbiddenText, enabled);
	}

	/** What the monitor checks now. */
	private CheckTarget target() {
		return new CheckTarget(id != null ? id : 0, url, method, timeoutMs, expectedStatus, expectedText,
				forbiddenText);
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
		this.expectedText = settings.expectedText();
		this.forbiddenText = settings.forbiddenText();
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

	String getExpectedText() {
		return expectedText;
	}

	String getForbiddenText() {
		return forbiddenText;
	}

	boolean isEnabled() {
		return enabled;
	}

	MonitorStatus getStatus() {
		return status;
	}

	/** Null until an answer came over TLS. */
	TlsCertificate getCertificate() {
		return certificateHost != null ? new TlsCertificate(certificateHost, certificateExpiresAt) : null;
	}

	/** Whether the owner was warned that the current certificate is about to expire. */
	boolean isCertificateExpiring() {
		return certificateWarnedDays != null && Objects.equals(certificateWarnedHost, certificateHost)
				&& Objects.equals(certificateWarnedExpiresAt, certificateExpiresAt);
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

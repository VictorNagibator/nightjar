package dev.nightjar.checker;

import java.sql.Types;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import dev.nightjar.engine.CertificateExpiry;
import dev.nightjar.engine.CheckError;
import dev.nightjar.engine.CheckResult;
import dev.nightjar.monitor.CheckOutcome;
import dev.nightjar.monitor.CheckTarget;
import dev.nightjar.monitor.MonitorEvent;
import dev.nightjar.monitor.Monitors;
import dev.nightjar.monitor.TlsCertificate;

import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Component
class CheckHistory {

	private final JdbcClient jdbc;

	private final Monitors monitors;

	CheckHistory(JdbcClient jdbc, Monitors monitors) {
		this.jdbc = jdbc;
		this.monitors = monitors;
	}

	/**
	 * How long past its next scheduled check a result still counts as watching the
	 * monitor: checks start up to a second late, later still when all slots are busy or,
	 * with checker services, while the request waits in Kafka (30 seconds at most).
	 */
	static final Duration COVERAGE_GRACE = Duration.ofMinutes(1);

	/**
	 * Applies and stores the result unless the monitor changed while it was being checked.
	 * Each result covers the time from its check until the next one, or until the next
	 * one is overdue: a gap in coverage means that nobody was watching, as while the
	 * monitor is paused or the checker is down. Coverages never overlap.
	 */
	@Transactional
	public void record(CheckTarget target, CheckResult result) {
		// Under the lock, so that a report delivered twice at once is seen the second time.
		if (!monitors.lock(target.monitorId()) || known(target.monitorId(), result.checkedAt())) {
			return;
		}
		Optional<Instant> nextCheckAt = monitors.recordOutcome(target, outcome(result));
		if (nextCheckAt.isEmpty()) {
			return;
		}
		// Results of one monitor are stored one at a time, as its row is locked.
		jdbc.sql("""
				UPDATE check_results SET covers_until = :checkedAt
				WHERE monitor_id = :monitor AND checked_at < :checkedAt AND covers_until > :checkedAt
				""").param("monitor", target.monitorId()).param("checkedAt", utc(result.checkedAt())).update();
		jdbc.sql("""
				INSERT INTO check_results
				    (monitor_id, checked_at, covers_until, success, http_status, latency_ms, error_type)
				SELECT :monitor, :checkedAt, LEAST(:coversUntil, min(checked_at)), :success, :status, :latency, :error
				FROM check_results
				WHERE monitor_id = :monitor AND checked_at > :checkedAt
				""")
			.param("monitor", target.monitorId())
			.param("checkedAt", utc(result.checkedAt()))
			.param("coversUntil", utc(max(nextCheckAt.get(), result.checkedAt()).plus(COVERAGE_GRACE)))
			.param("success", result.success())
			.param("status", result.httpStatus(), Types.INTEGER)
			.param("latency", result.latencyMs(), Types.INTEGER)
			.param("error", result.errorType() != null ? result.errorType().name() : null, Types.VARCHAR)
			.update();
	}

	/**
	 * Ends the coverage of earlier results when the monitor is paused or pointed
	 * elsewhere: from then on they say nothing, and a pause counts as unwatched time.
	 */
	@EventListener
	@Transactional(propagation = Propagation.MANDATORY)
	public void on(MonitorEvent.Restarted restarted) {
		jdbc.sql("""
				UPDATE check_results SET covers_until = GREATEST(checked_at, :at)
				WHERE monitor_id = :monitor AND covers_until > :at
				""").param("monitor", restarted.monitor().id()).param("at", utc(restarted.at())).update();
	}

	private static CheckOutcome outcome(CheckResult result) {
		CertificateExpiry certificate = result.certificate();
		return new CheckOutcome(result.checkedAt(), result.describeFailure(), result.httpStatus() != null,
				certificate != null ? new TlsCertificate(certificate.host(), certificate.expiresAt()) : null);
	}

	private boolean known(long monitorId, Instant checkedAt) {
		return jdbc.sql("SELECT EXISTS (SELECT 1 FROM check_results WHERE monitor_id = ? AND checked_at = ?)")
			.params(monitorId, utc(checkedAt))
			.query(Boolean.class)
			.single();
	}

	/** Newest first, strictly older than {@code before}. */
	@Transactional(readOnly = true)
	public List<CheckResult> find(long monitorId, Instant before, int limit) {
		return jdbc.sql("""
				SELECT checked_at, success, http_status, latency_ms, error_type
				FROM check_results
				WHERE monitor_id = ? AND checked_at < ?
				ORDER BY checked_at DESC
				LIMIT ?
				""").params(monitorId, utc(before), limit).query((rs, _) -> {
			String error = rs.getString("error_type");
			return new CheckResult(rs.getObject("checked_at", OffsetDateTime.class).toInstant(),
					rs.getBoolean("success"), rs.getObject("http_status", Integer.class),
					rs.getObject("latency_ms", Integer.class), error != null ? CheckError.valueOf(error) : null,
					null);
		}).list();
	}

	private static Instant max(Instant a, Instant b) {
		return a.isAfter(b) ? a : b;
	}

	private static OffsetDateTime utc(Instant instant) {
		return instant.atOffset(ZoneOffset.UTC);
	}

}

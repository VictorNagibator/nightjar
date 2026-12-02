package dev.nightjar.checker;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;

import dev.nightjar.monitor.CheckOutcome;
import dev.nightjar.monitor.CheckTarget;
import dev.nightjar.monitor.Monitors;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
class CheckHistory {

	private final JdbcClient jdbc;

	private final Monitors monitors;

	CheckHistory(JdbcClient jdbc, Monitors monitors) {
		this.jdbc = jdbc;
		this.monitors = monitors;
	}

	/** Applies and stores the result unless the monitor changed while it was being checked. */
	@Transactional
	public void record(CheckTarget target, CheckResult result) {
		if (!monitors.recordOutcome(target, new CheckOutcome(result.checkedAt(), result.describeFailure()))) {
			return;
		}
		jdbc.sql("""
				INSERT INTO check_results (monitor_id, checked_at, success, http_status, latency_ms, error_type)
				VALUES (?, ?, ?, ?, ?, ?)
				""")
			.params(target.monitorId(), utc(result.checkedAt()), result.success(), result.httpStatus(),
					result.latencyMs(), result.errorType() != null ? result.errorType().name() : null)
			.update();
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
					rs.getObject("latency_ms", Integer.class), error != null ? CheckError.valueOf(error) : null);
		}).list();
	}

	private static OffsetDateTime utc(Instant instant) {
		return instant.atOffset(ZoneOffset.UTC);
	}

}

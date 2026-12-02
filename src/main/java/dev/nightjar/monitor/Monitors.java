package dev.nightjar.monitor;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** What the monitor module offers to other modules. */
@Component
public class Monitors {

	private final JdbcClient jdbc;

	private final MonitorRepository repository;

	private final Clock clock;

	Monitors(JdbcClient jdbc, MonitorRepository repository, Clock clock) {
		this.jdbc = jdbc;
		this.repository = repository;
		this.clock = clock;
	}

	/**
	 * Takes up to {@code limit} due monitors and schedules their next check. SKIP LOCKED
	 * lets several instances claim at once without taking the same monitor. If an
	 * instance dies after claiming, only that one check is lost.
	 */
	@Transactional
	public List<CheckTarget> claimDue(int limit) {
		// MATERIALIZED: the planner must not run the locking subquery more than once.
		return jdbc.sql("""
				WITH due AS MATERIALIZED (
				    SELECT id FROM monitors
				    WHERE enabled AND next_check_at <= :now
				    ORDER BY next_check_at
				    LIMIT :limit
				    FOR UPDATE SKIP LOCKED
				)
				UPDATE monitors m
				SET next_check_at = :now + m.interval_sec * interval '1 second'
				FROM due
				WHERE m.id = due.id
				RETURNING m.id AS monitor_id, m.url, m.method, m.timeout_ms, m.expected_status
				""")
			.param("now", OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC))
			.param("limit", limit)
			.query(CheckTarget.class)
			.list();
	}

	/**
	 * Locks the monitor until the surrounding transaction ends.
	 * @return false if it was deleted, paused or pointed elsewhere since it was claimed,
	 * in which case the result of the check is meaningless
	 */
	@Transactional(propagation = Propagation.MANDATORY)
	public boolean lockIfUnchanged(CheckTarget target) {
		return jdbc.sql("""
				SELECT id FROM monitors
				WHERE id = :id AND enabled AND url = :url AND method = :method
				  AND expected_status = :expectedStatus
				FOR UPDATE
				""")
			.param("id", target.monitorId())
			.param("url", target.url())
			.param("method", target.method().name())
			.param("expectedStatus", target.expectedStatus())
			.query(Long.class)
			.optional()
			.isPresent();
	}

	/** Responds with 404 unless the monitor exists and belongs to the user. */
	@Transactional(readOnly = true)
	public void requireOwned(long userId, long monitorId) {
		if (!repository.existsByIdAndUserId(monitorId, userId)) {
			throw new MonitorNotFoundException(monitorId);
		}
	}

}

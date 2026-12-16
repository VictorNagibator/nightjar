package dev.nightjar.monitor;

import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** What the monitor module offers to other modules. */
@Component
public class Monitors {

	private static final Comparator<MonitorState> BY_NAME = Comparator
		.comparing(MonitorState::name, String.CASE_INSENSITIVE_ORDER)
		.thenComparingLong(MonitorState::id);

	private final JdbcClient jdbc;

	private final MonitorRepository repository;

	private final Clock clock;

	private final ApplicationEventPublisher events;

	Monitors(JdbcClient jdbc, MonitorRepository repository, Clock clock, ApplicationEventPublisher events) {
		this.jdbc = jdbc;
		this.repository = repository;
		this.clock = clock;
		this.events = events;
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
				RETURNING m.id AS monitor_id, m.url, m.method, m.timeout_ms, m.expected_status, m.expected_text,
				    m.forbidden_text
				""")
			.param("now", OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC))
			.param("limit", limit)
			.query(CheckTarget.class)
			.list();
	}

	/**
	 * Locks the monitor's row until the transaction ends, so that results of one monitor
	 * are handled one at a time.
	 * @return false if the monitor no longer exists
	 */
	@Transactional(propagation = Propagation.MANDATORY)
	public boolean lock(long monitorId) {
		return repository.findForUpdate(monitorId).isPresent();
	}

	/**
	 * Applies the result of a check to the monitor and publishes a {@link MonitorEvent} if
	 * it went down or recovered, or if its certificate is about to expire. The row stays
	 * locked until the transaction ends.
	 * @return when the monitor is due to be checked next, or empty if it was deleted,
	 * paused or pointed elsewhere since it was claimed, in which case the result is
	 * meaningless
	 */
	@Transactional(propagation = Propagation.MANDATORY)
	public Optional<Instant> recordOutcome(CheckTarget target, CheckOutcome outcome) {
		Monitor monitor = repository.findForUpdate(target.monitorId()).orElse(null);
		if (monitor == null || !monitor.matches(target)) {
			return Optional.empty();
		}
		monitor.recordCheck(outcome, clock.instant()).forEach(events::publishEvent);
		return Optional.of(monitor.getNextCheckAt());
	}

	/** The user's monitors, by name. */
	@Transactional(readOnly = true)
	public List<MonitorState> findOwned(long userId) {
		return repository.findByUserId(userId).stream().map(MonitorState::of).sorted(BY_NAME).toList();
	}

	/** Those of the given monitors that belong to the user, by name; others are left out. */
	@Transactional(readOnly = true)
	public List<MonitorState> findOwned(long userId, Collection<Long> ids) {
		if (ids.isEmpty()) {
			return List.of();
		}
		return repository.findByUserIdAndIdIn(userId, ids).stream().map(MonitorState::of).sorted(BY_NAME).toList();
	}

	/** Responds with 404 unless the monitor exists and belongs to the user. */
	@Transactional(readOnly = true)
	public void requireOwned(long userId, long monitorId) {
		if (!repository.existsByIdAndUserId(monitorId, userId)) {
			throw new MonitorNotFoundException(monitorId);
		}
	}

}

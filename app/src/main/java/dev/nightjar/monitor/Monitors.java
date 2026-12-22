package dev.nightjar.monitor;

import java.time.Clock;
import java.time.Instant;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import static dev.nightjar.common.SqlTime.utc;

/** What the monitor module offers to other modules. */
@Component
public class Monitors {

	private static final Comparator<MonitorState> BY_NAME = Comparator
		.comparing(MonitorState::name, String.CASE_INSENSITIVE_ORDER)
		.thenComparingLong(MonitorState::id);

	private final JdbcClient jdbc;

	private final MonitorRepository repository;

	private final MaintenanceWindows maintenance;

	private final Clock clock;

	private final ApplicationEventPublisher events;

	Monitors(JdbcClient jdbc, MonitorRepository repository, MaintenanceWindows maintenance, Clock clock,
			ApplicationEventPublisher events) {
		this.jdbc = jdbc;
		this.repository = repository;
		this.maintenance = maintenance;
		this.clock = clock;
		this.events = events;
	}

	/**
	 * Takes up to {@code limit} due monitors and schedules their next check. SKIP LOCKED
	 * lets several instances claim at once without taking the same monitor. If no result
	 * follows, such as when the instance dies, the monitor is due again after its interval
	 * or {@link Monitor#RETRY_DELAY}, whichever is shorter. Monitors under maintenance stay
	 * due until it ends, and none is left unchecked for long after it.
	 */
	@Transactional
	public List<CheckTarget> claimDue(int limit) {
		Instant now = clock.instant();
		// MATERIALIZED: the planner must not run the locking subquery more than once.
		return jdbc.sql("""
				WITH due AS MATERIALIZED (
				    SELECT id FROM monitors
				    WHERE enabled AND next_check_at <= :now AND NOT EXISTS (
				        SELECT 1 FROM maintenance_window_monitors wm
				        JOIN maintenance_windows w ON w.id = wm.window_id
				        WHERE wm.monitor_id = monitors.id AND w.starts_at <= :now AND w.ends_at > :now)
				    ORDER BY next_check_at
				    LIMIT :limit
				    FOR UPDATE SKIP LOCKED
				)
				UPDATE monitors m
				SET next_check_at = LEAST(:now + m.interval_sec * interval '1 second', :retryAt, (
				    SELECT min(w.ends_at) FROM maintenance_window_monitors wm
				    JOIN maintenance_windows w ON w.id = wm.window_id
				    WHERE wm.monitor_id = m.id AND w.ends_at > :now))
				FROM due
				WHERE m.id = due.id
				RETURNING m.id AS monitor_id, m.url, m.method, m.timeout_ms, m.expected_status, m.expected_text,
				    m.forbidden_text
				""")
			.param("now", utc(now))
			.param("retryAt", utc(now.plus(Monitor.RETRY_DELAY)))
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
	 * paused or pointed elsewhere since it was claimed, or if the check ran during
	 * maintenance, in which case the result is meaningless
	 */
	@Transactional(propagation = Propagation.MANDATORY)
	public Optional<Instant> recordOutcome(CheckTarget target, CheckOutcome outcome) {
		Monitor monitor = repository.findForUpdate(target.monitorId()).orElse(null);
		if (monitor == null || !monitor.matches(target)) {
			return Optional.empty();
		}
		MaintenanceWindows.Around around = maintenance.around(target.monitorId(), outcome.checkedAt());
		if (around.runningUntil().isPresent()) {
			monitor.checkAfterMaintenance(around.runningUntil().get(), clock.instant());
			return Optional.empty();
		}
		around.lastEnd().ifPresent(monitor::forgetFailuresBefore);
		monitor.recordCheck(outcome, clock.instant()).forEach(events::publishEvent);
		around.nextEnd().ifPresent(monitor::checkBy);
		return Optional.of(monitor.getNextCheckAt());
	}

	/** The user's monitors, by name. */
	@Transactional(readOnly = true)
	public List<MonitorState> findOwned(long userId) {
		return states(repository.findByUserId(userId));
	}

	/** Those of the given monitors that belong to the user, by name; others are left out. */
	@Transactional(readOnly = true)
	public List<MonitorState> findOwned(long userId, Collection<Long> ids) {
		if (ids.isEmpty()) {
			return List.of();
		}
		return states(repository.findByUserIdAndIdIn(userId, ids));
	}

	/** Responds with 404 unless the monitor exists and belongs to the user. */
	@Transactional(readOnly = true)
	public void requireOwned(long userId, long monitorId) {
		if (!repository.existsByIdAndUserId(monitorId, userId)) {
			throw new MonitorNotFoundException(monitorId);
		}
	}

	/** Responds with 404 unless all of the monitors exist and belong to the user. */
	@Transactional(readOnly = true)
	public void requireOwned(long userId, Collection<Long> monitorIds) {
		Set<Long> missing = new TreeSet<>(monitorIds);
		if (missing.isEmpty()) {
			return;
		}
		repository.findByUserIdAndIdIn(userId, monitorIds).forEach((monitor) -> missing.remove(monitor.getId()));
		if (!missing.isEmpty()) {
			throw new MonitorNotFoundException(missing.iterator().next());
		}
	}

	private List<MonitorState> states(List<Monitor> monitors) {
		Set<Long> underMaintenance = maintenance.running(monitors.stream().map(Monitor::getId).toList()).keySet();
		return monitors.stream()
			.map((monitor) -> MonitorState.of(monitor, underMaintenance.contains(monitor.getId())))
			.sorted(BY_NAME)
			.toList();
	}

}

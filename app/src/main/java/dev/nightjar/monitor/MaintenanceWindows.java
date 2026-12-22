package dev.nightjar.monitor;

import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.ErrorResponseException;

/**
 * Planned work. A window never begins in the past, and one that is over never changes:
 * statistics of past hours are final.
 */
@Component
class MaintenanceWindows {

	static final Duration LONGEST = Duration.ofDays(30);

	static final Duration FURTHEST = Duration.ofDays(366);

	/** Past windows are only shown for reference: their hours are aggregated long before. */
	private static final Duration RETENTION = Duration.ofDays(90);

	private static final int SHOWN = 50;

	private static final String SELECT = """
			SELECT w.id, w.title, w.starts_at, w.ends_at,
			       array_agg(m.id ORDER BY lower(m.name), m.id) FILTER (WHERE m.id IS NOT NULL) AS monitor_ids,
			       array_agg(m.name ORDER BY lower(m.name), m.id) FILTER (WHERE m.id IS NOT NULL) AS monitor_names
			FROM maintenance_windows w
			LEFT JOIN maintenance_window_monitors wm ON wm.window_id = w.id
			LEFT JOIN monitors m ON m.id = wm.monitor_id
			WHERE w.user_id = :user
			""";

	private final JdbcClient jdbc;

	private final MonitorRepository monitors;

	private final MonitorProperties properties;

	private final Clock clock;

	MaintenanceWindows(JdbcClient jdbc, MonitorRepository monitors, MonitorProperties properties, Clock clock) {
		this.jdbc = jdbc;
		this.monitors = monitors;
		this.properties = properties;
		this.clock = clock;
	}

	/** Those running or planned, then the latest past ones; the latest start first in each. */
	@Transactional(readOnly = true)
	public List<MaintenanceWindow> list(long userId) {
		return jdbc.sql(SELECT + " GROUP BY w.id ORDER BY w.ends_at > :now DESC, w.starts_at DESC, w.id DESC LIMIT :limit")
			.param("user", userId)
			.param("now", utc(clock.instant()))
			.param("limit", SHOWN)
			.query(MaintenanceWindows::map)
			.list();
	}

	/** Responds with 404 unless the window exists and belongs to the user. */
	@Transactional(readOnly = true)
	public MaintenanceWindow get(long userId, long id) {
		return jdbc.sql(SELECT + " AND w.id = :id GROUP BY w.id")
			.param("user", userId)
			.param("id", id)
			.query(MaintenanceWindows::map)
			.optional()
			.orElseThrow(() -> new ErrorResponseException(HttpStatus.NOT_FOUND));
	}

	/**
	 * @param startsAt null for now, as is any time in the past
	 * @throws MaintenanceException if the period or the monitors will not do, or the user
	 * has as many windows planned as allowed
	 */
	@Transactional
	public MaintenanceWindow plan(long userId, String title, Instant startsAt, Instant endsAt, Set<Long> monitorIds) {
		Instant now = clock.instant();
		Instant start = (startsAt == null || startsAt.isBefore(now)) ? now : startsAt;
		if (!endsAt.isAfter(start)) {
			throw MaintenanceException.invalid("The maintenance must end in the future and after it starts");
		}
		if (start.isAfter(now.plus(FURTHEST))) {
			throw MaintenanceException.invalid("The maintenance must start within a year");
		}
		if (endsAt.isAfter(start.plus(LONGEST))) {
			throw MaintenanceException
				.invalid("The maintenance may last %d days at most".formatted(LONGEST.toDays()));
		}
		if (monitorIds.isEmpty()) {
			throw MaintenanceException.invalid("Choose at least one monitor");
		}
		// Without the lock, parallel requests could all see room for one more.
		monitors.lockOwner(userId);
		if (monitors.findByUserIdAndIdIn(userId, monitorIds).size() < monitorIds.size()) {
			throw MaintenanceException.invalid("Some of these monitors do not exist");
		}
		if (countPlanned(userId, now) >= properties.maxMaintenanceWindowsPerUser()) {
			throw MaintenanceException.limitReached(properties.maxMaintenanceWindowsPerUser());
		}
		jdbc.sql("DELETE FROM maintenance_windows WHERE user_id = ? AND ends_at < ?")
			.params(userId, utc(now.minus(RETENTION)))
			.update();
		long id = jdbc
			.sql("INSERT INTO maintenance_windows (user_id, title, starts_at, ends_at) VALUES (?, ?, ?, ?) RETURNING id")
			.params(userId, title, utc(start), utc(endsAt))
			.query(Long.class)
			.single();
		jdbc.sql("""
				INSERT INTO maintenance_window_monitors (window_id, monitor_id)
				SELECT :window, id FROM monitors WHERE user_id = :user AND id IN (:monitors)
				""").param("window", id).param("user", userId).param("monitors", monitorIds).update();
		checkBy(id, endsAt);
		return get(userId, id);
	}

	/**
	 * Calls off a window that has not begun, and ends one that is running now.
	 * @throws MaintenanceException if it is over
	 */
	@Transactional
	public void end(long userId, long id) {
		MaintenanceWindow window = get(userId, id);
		Instant now = clock.instant();
		if (window.endedBy(now)) {
			throw MaintenanceException.over();
		}
		if (window.startedBy(now)) {
			jdbc.sql("UPDATE maintenance_windows SET ends_at = ? WHERE id = ?").params(utc(now), id).update();
			checkBy(id, now);
		}
		else {
			jdbc.sql("DELETE FROM maintenance_windows WHERE id = ?").param(id).update();
		}
	}

	/** When the running maintenance of each of these monitors ends; others are left out. */
	@Transactional(readOnly = true)
	public Map<Long, Instant> running(Collection<Long> monitorIds) {
		if (monitorIds.isEmpty()) {
			return Map.of();
		}
		Map<Long, Instant> running = new HashMap<>();
		jdbc.sql("""
				SELECT wm.monitor_id, max(w.ends_at) AS ends_at
				FROM maintenance_window_monitors wm
				JOIN maintenance_windows w ON w.id = wm.window_id
				WHERE wm.monitor_id IN (:monitors) AND w.starts_at <= :now AND w.ends_at > :now
				GROUP BY wm.monitor_id
				""")
			.param("monitors", monitorIds)
			.param("now", utc(clock.instant()))
			.query((rs) -> {
				running.put(rs.getLong("monitor_id"), instant(rs, "ends_at"));
			});
		return running;
	}

	/** What maintenance means for a check of the monitor that ran at the given time. */
	@Transactional(propagation = Propagation.MANDATORY)
	public Around around(long monitorId, Instant at) {
		return jdbc.sql("""
				SELECT max(w.ends_at) FILTER (WHERE w.starts_at <= :at AND w.ends_at > :at) AS running_until,
				       max(w.ends_at) FILTER (WHERE w.ends_at <= :at) AS last_end,
				       min(w.ends_at) FILTER (WHERE w.ends_at > :at) AS next_end
				FROM maintenance_window_monitors wm
				JOIN maintenance_windows w ON w.id = wm.window_id
				WHERE wm.monitor_id = :monitor
				""")
			.param("monitor", monitorId)
			.param("at", utc(at))
			.query((rs, _) -> new Around(optionalInstant(rs, "running_until"), optionalInstant(rs, "last_end"),
					optionalInstant(rs, "next_end")))
			.single();
	}

	private int countPlanned(long userId, Instant now) {
		return jdbc.sql("SELECT count(*) FROM maintenance_windows WHERE user_id = ? AND ends_at > ?")
			.params(userId, utc(now))
			.query(Integer.class)
			.single();
	}

	/** A long interval must not leave the sites unchecked for hours after the work. */
	private void checkBy(long windowId, Instant latest) {
		jdbc.sql("""
				UPDATE monitors SET next_check_at = :latest
				WHERE id IN (SELECT monitor_id FROM maintenance_window_monitors WHERE window_id = :window)
				    AND next_check_at > :latest
				""").param("latest", utc(latest)).param("window", windowId).update();
	}

	private static MaintenanceWindow map(ResultSet rs, int rowNumber) throws SQLException {
		List<MaintenanceWindow.Target> targets = new ArrayList<>();
		Array ids = rs.getArray("monitor_ids");
		if (ids != null) {
			Long[] idValues = (Long[]) ids.getArray();
			String[] names = (String[]) rs.getArray("monitor_names").getArray();
			for (int i = 0; i < idValues.length; i++) {
				targets.add(new MaintenanceWindow.Target(idValues[i], names[i]));
			}
		}
		return new MaintenanceWindow(rs.getLong("id"), rs.getString("title"), instant(rs, "starts_at"),
				instant(rs, "ends_at"), targets);
	}

	private static Instant instant(ResultSet rs, String column) throws SQLException {
		return rs.getObject(column, OffsetDateTime.class).toInstant();
	}

	private static Optional<Instant> optionalInstant(ResultSet rs, String column) throws SQLException {
		return Optional.ofNullable(rs.getObject(column, OffsetDateTime.class)).map(OffsetDateTime::toInstant);
	}

	private static OffsetDateTime utc(Instant instant) {
		return instant.atOffset(ZoneOffset.UTC);
	}

	/**
	 * @param runningUntil when the window that the check fell into ends, if it did
	 * @param lastEnd when the latest window before the check ended
	 * @param nextEnd when the first window to end after the check does so, running or planned
	 */
	record Around(Optional<Instant> runningUntil, Optional<Instant> lastEnd, Optional<Instant> nextEnd) {
	}

}

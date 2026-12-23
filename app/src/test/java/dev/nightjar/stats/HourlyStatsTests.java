package dev.nightjar.stats;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import dev.nightjar.TestcontainersConfiguration;
import dev.nightjar.user.CurrentUser;
import dev.nightjar.user.WithUser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.hamcrest.Matchers.closeTo;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@WithUser
@Import(TestcontainersConfiguration.class)
@Transactional
class HourlyStatsTests {

	private static final Instant START = Instant.parse("2026-01-01T00:00:00Z");

	@Autowired
	HourlyStats stats;

	@Autowired
	CurrentUser currentUser;

	@Autowired
	JdbcClient jdbc;

	@Autowired
	MockMvc mvc;

	private long monitor;

	@BeforeEach
	void createMonitor() {
		jdbc.sql("DELETE FROM check_results").update();
		monitor = insertMonitor(currentUser.id());
	}

	/**
	 * The first hour is watched throughout, with a resolved incident from :30 to :40. In
	 * the second the monitor is paused at :30, while an incident that began at :20 is
	 * still open: only the watched ten minutes of it count.
	 */
	@Test
	void countsDowntimeOnlyWhileTheMonitorIsWatched() {
		watchMinutes(0, 60, 30, 40);
		watchMinutes(60, 90, 80, 90);
		incident(30, 40);
		incident(80, null);

		assertThat(stats.aggregate(START.plus(Duration.ofMinutes(125)))).isFalse();

		assertThat(stored()).containsExactly(
				new HourlyStat(START, 3_600_000, 600_000, 60, 10, 100, 100),
				new HourlyStat(START.plus(Duration.ofHours(1)), 1_800_000, 600_000, 30, 10, 100, 100));
		assertThat(stored().getFirst().uptime()).isEqualTo(5.0 / 6);
	}

	/**
	 * One window covers minutes 10 to 20, another 15 to 30, within an incident from :25 to
	 * :40: ten minutes of it are left, of the forty watched.
	 */
	@Test
	void leavesMaintenanceOut() {
		watchMinutes(0, 60, 25, 40);
		incident(25, 40);
		maintenance(10, 20);
		maintenance(15, 30);

		stats.aggregate(START.plus(Duration.ofMinutes(65)));

		assertThat(stored()).extracting(HourlyStat::observedMs, HourlyStat::downMs)
			.containsExactly(tuple(2_400_000L, 600_000L));
	}

	@Test
	void aggregatesEachHourOnceItIsFinal() {
		watchMinutes(0, 70, 0, 0);
		Instant now = START.plus(Duration.ofMinutes(64));

		stats.aggregate(now);

		assertThat(stored()).isEmpty();
		stats.aggregate(now.plus(Duration.ofMinutes(1)));
		assertThat(stored()).extracting(HourlyStat::hour).containsExactly(START);
	}

	@Test
	void catchesUpADayAtATime() {
		watchMinutes(0, 1, 0, 0);
		Instant now = START.plus(Duration.ofDays(2)).plus(Duration.ofMinutes(65));

		assertThat(stats.aggregate(now)).isTrue();
		assertThat(stats.aggregate(now)).isTrue();
		assertThat(stats.aggregate(now)).isFalse();
		assertThat(stored()).extracting(HourlyStat::checks).containsExactly(1);
	}

	@Test
	void addsTheHoursNotYetAggregated() {
		watchMinutes(0, 90, 0, 0);
		incident(70, null);
		stats.aggregate(START.plus(Duration.ofMinutes(65)));

		List<HourlyStat> hours = stats.find(monitor, START.plus(Duration.ofMinutes(10)),
				START.plus(Duration.ofMinutes(80)));

		assertThat(hours).extracting(HourlyStat::hour).containsExactly(START, START.plus(Duration.ofHours(1)));
		assertThat(hours.getLast().observedMs()).isEqualTo(Duration.ofMinutes(20).toMillis());
		assertThat(hours.getLast().downMs()).isEqualTo(Duration.ofMinutes(10).toMillis());
	}

	@Test
	void keepsMonitorsApartWhenReadTogether() {
		watchMinutes(0, 90, 0, 0);
		long other = jdbc.sql("""
				INSERT INTO monitors (user_id, name, url) VALUES (?, 'Idle', 'https://example.com') RETURNING id""")
			.param(currentUser.id())
			.query(Long.class)
			.single();
		stats.aggregate(START.plus(Duration.ofMinutes(65)));

		Map<Long, List<HourlyStat>> found = stats.find(List.of(monitor, other), START, START.plus(Duration.ofMinutes(90)));

		assertThat(found.get(monitor)).hasSize(2)
			.isEqualTo(stats.find(monitor, START, START.plus(Duration.ofMinutes(90))));
		assertThat(found.get(other)).isEmpty();
	}

	@Test
	void prunesOnlyAggregatedResults() {
		watchMinutes(0, 60, 0, 0);
		Instant now = START.plus(Duration.ofDays(32));

		stats.prune(now);
		assertThat(checkCount()).isEqualTo(60);

		while (stats.aggregate(now)) {
			// Up to date.
		}
		stats.prune(now);

		assertThat(checkCount()).isZero();
		assertThat(stored()).hasSize(1);
		stats.prune(START.plus(Duration.ofDays(401)));
		assertThat(stored()).isEmpty();
	}

	@Test
	void prunesIncidentsLongOver() {
		incident(30, 40);
		incident(80, null);

		stats.prune(START.plus(Duration.ofDays(399)));
		assertThat(incidents()).isEqualTo(2);

		stats.prune(START.plus(Duration.ofDays(401)));
		assertThat(incidents()).isEqualTo(1);
	}

	@Test
	void reportsUptimeOfRecentPeriods() throws Exception {
		Instant now = Instant.now();
		insertCheck(now.minus(Duration.ofMinutes(30)), now.plus(Duration.ofMinutes(1)), true);
		jdbc.sql("INSERT INTO incidents (monitor_id, started_at, cause) VALUES (?, ?, 'Timeout')")
			.params(monitor, utc(now.minus(Duration.ofMinutes(10))))
			.update();

		mvc.perform(get("/api/v1/monitors/{id}/uptime", monitor))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.last24Hours.uptime").value(closeTo(2.0 / 3, 0.01)))
			.andExpect(jsonPath("$.last24Hours.observedSeconds").value(closeTo(1800.0, 5.0), Double.class))
			.andExpect(jsonPath("$.last90Days.downtimeSeconds").value(closeTo(600.0, 5.0), Double.class));
		mvc.perform(get("/api/v1/monitors/{id}/stats", monitor))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.hours[*].checks").value(hasItem(1)));
	}

	@Test
	void reportsNoUptimeForAnUnwatchedMonitor() throws Exception {
		mvc.perform(get("/api/v1/monitors/{id}/uptime", monitor))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.last7Days.uptime").value(nullValue()))
			.andExpect(jsonPath("$.last7Days.observedSeconds").value(0));
	}

	@Test
	void refusesTooLongRangesAndOtherUsersMonitors() throws Exception {
		mvc.perform(get("/api/v1/monitors/{id}/stats", monitor).param("from", "2020-01-01T00:00:00Z"))
			.andExpect(status().isBadRequest());
		long foreign = insertMonitor(jdbc.sql("INSERT INTO users (email, password_hash) VALUES ('bob@example.com', '!') RETURNING id")
			.query(Long.class)
			.single());
		mvc.perform(get("/api/v1/monitors/{id}/uptime", foreign)).andExpect(status().isNotFound());
		mvc.perform(get("/api/v1/monitors/{id}/stats", foreign)).andExpect(status().isNotFound());
	}

	/** One check a minute in [from, to); those in [failFrom, failTo) fail. */
	private void watchMinutes(int from, int to, int failFrom, int failTo) {
		for (int minute = from; minute < to; minute++) {
			Instant at = START.plus(Duration.ofMinutes(minute));
			insertCheck(at, at.plus(Duration.ofMinutes(1)), minute < failFrom || minute >= failTo);
		}
	}

	private void insertCheck(Instant at, Instant coversUntil, boolean success) {
		jdbc.sql("""
				INSERT INTO check_results (monitor_id, checked_at, covers_until, success, http_status, latency_ms)
				VALUES (?, ?, ?, ?, ?, ?)""")
			.params(monitor, utc(at), utc(coversUntil), success, success ? 200 : null, success ? 100 : null)
			.update();
	}

	private int incidents() {
		return jdbc.sql("SELECT count(*) FROM incidents WHERE monitor_id = ?").param(monitor).query(Integer.class).single();
	}

	private void incident(int startMinute, Integer endMinute) {
		jdbc.sql("""
				INSERT INTO incidents (monitor_id, started_at, resolved_at, resolution, cause)
				VALUES (?, ?, ?, ?, 'Timeout')""")
			.params(monitor, utc(START.plus(Duration.ofMinutes(startMinute))),
					endMinute != null ? utc(START.plus(Duration.ofMinutes(endMinute))) : null,
					endMinute != null ? "RECOVERED" : null)
			.update();
	}

	private void maintenance(int startMinute, int endMinute) {
		long window = jdbc.sql("""
				INSERT INTO maintenance_windows (user_id, title, starts_at, ends_at)
				VALUES (?, 'Upgrade', ?, ?) RETURNING id""")
			.params(currentUser.id(), utc(START.plus(Duration.ofMinutes(startMinute))),
					utc(START.plus(Duration.ofMinutes(endMinute))))
			.query(Long.class)
			.single();
		jdbc.sql("INSERT INTO maintenance_window_monitors VALUES (?, ?)").params(window, monitor).update();
	}

	private long insertMonitor(long userId) {
		return jdbc.sql("INSERT INTO monitors (user_id, name, url) VALUES (?, 'Shop', 'https://example.com') RETURNING id")
			.param(userId)
			.query(Long.class)
			.single();
	}

	private List<HourlyStat> stored() {
		return jdbc.sql("""
				SELECT hour, observed_ms, down_ms, checks, failed_checks, avg_latency_ms, p95_latency_ms
				FROM monitor_hourly_stats WHERE monitor_id = ? ORDER BY hour""")
			.param(monitor)
			.query((rs, _) -> new HourlyStat(rs.getObject(1, OffsetDateTime.class).toInstant(), rs.getLong(2),
					rs.getLong(3), rs.getInt(4), rs.getInt(5), rs.getObject(6, Integer.class),
					rs.getObject(7, Integer.class)))
			.list();
	}

	private long checkCount() {
		return jdbc.sql("SELECT count(*) FROM check_results").query(Long.class).single();
	}

	private static OffsetDateTime utc(Instant instant) {
		return instant.atOffset(ZoneOffset.UTC);
	}

}

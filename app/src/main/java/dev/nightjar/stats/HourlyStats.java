package dev.nightjar.stats;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import static dev.nightjar.common.SqlTime.instant;
import static dev.nightjar.common.SqlTime.utc;

/**
 * Statistics per monitor and hour, computed from check results and incidents. Finished
 * hours are aggregated once and stored, so that months of history stay cheap to read
 * after the individual results are gone; the hours since are computed on the fly.
 * <p>
 * This module reads the tables of the monitor, checker and incident modules directly: it
 * is a read model over their data and changes nothing there but the removal of old rows.
 */
@Component
class HourlyStats {

	/** The longest a check result can cover: the maximum interval and a minute of grace. */
	private static final String MAX_COVERAGE = "interval '25 hours'";

	/** Hours to aggregate per run, so that catching up after a long stop takes small steps. */
	private static final Duration MAX_BATCH = Duration.ofDays(1);

	/**
	 * Computes statistics for the hours from {@code :from}, which must be the start of an
	 * hour, to {@code :to}; the last hour may be partial. Coverages of one monitor never
	 * overlap, and neither do its incidents, so plain sums give the times. An incident
	 * still open counts until {@code :now}. Time under maintenance is cut out of the
	 * coverage, so it counts neither for nor against the monitor.
	 */
	private static final String COMPUTE = """
			WITH buckets AS (
			    SELECT b AS bucket_start, LEAST(b + interval '1 hour', :to) AS bucket_end
			    FROM generate_series(:from, :to - interval '1 microsecond', interval '1 hour') AS b
			),
			maintenance AS (
			    SELECT wm.monitor_id, range_agg(tstzrange(w.starts_at, w.ends_at)) AS periods
			    FROM maintenance_windows w
			    JOIN maintenance_window_monitors wm ON wm.window_id = w.id
			    WHERE w.starts_at < :to AND w.ends_at > :from
			    GROUP BY wm.monitor_id
			),
			watched AS (
			    SELECT c.monitor_id, b.bucket_start,
			           GREATEST(c.checked_at, b.bucket_start) AS s, LEAST(c.covers_until, b.bucket_end) AS e
			    FROM check_results c
			    JOIN buckets b ON c.checked_at < b.bucket_end AND c.covers_until > b.bucket_start
			    WHERE c.checked_at < :to AND c.checked_at > :from - %1$s AND c.covers_until > :from %2$s
			),
			covered AS (
			    SELECT w.monitor_id, w.bucket_start, lower(period) AS s, upper(period) AS e
			    FROM watched w
			    LEFT JOIN maintenance m ON m.monitor_id = w.monitor_id
			    CROSS JOIN LATERAL unnest(tstzmultirange(tstzrange(w.s, w.e))
			        - COALESCE(m.periods, '{}'::tstzmultirange)) AS period
			),
			observed AS (
			    SELECT monitor_id, bucket_start, sum(e - s) AS observed FROM covered GROUP BY monitor_id, bucket_start
			),
			down AS (
			    SELECT v.monitor_id, v.bucket_start,
			           sum(LEAST(v.e, COALESCE(i.resolved_at, :now)) - GREATEST(v.s, i.started_at)) AS down
			    FROM covered v
			    JOIN incidents i ON i.monitor_id = v.monitor_id
			        AND i.started_at < v.e AND COALESCE(i.resolved_at, :now) > v.s
			    GROUP BY v.monitor_id, v.bucket_start
			),
			checks AS (
			    SELECT c.monitor_id, b.bucket_start, count(*) AS checks, count(*) FILTER (WHERE NOT c.success) AS failed,
			           avg(c.latency_ms) AS avg_latency,
			           percentile_cont(0.95) WITHIN GROUP (ORDER BY c.latency_ms) AS p95_latency
			    FROM check_results c
			    JOIN buckets b ON c.checked_at >= b.bucket_start AND c.checked_at < b.bucket_end
			    WHERE c.checked_at >= :from AND c.checked_at < :to %2$s
			    GROUP BY c.monitor_id, b.bucket_start
			)
			SELECT COALESCE(o.monitor_id, k.monitor_id) AS monitor_id,
			       COALESCE(o.bucket_start, k.bucket_start) AS hour,
			       COALESCE(round(extract(epoch FROM o.observed) * 1000), 0)::bigint AS observed_ms,
			       COALESCE(round(extract(epoch FROM d.down) * 1000), 0)::bigint AS down_ms,
			       COALESCE(k.checks, 0)::integer AS checks,
			       COALESCE(k.failed, 0)::integer AS failed_checks,
			       round(k.avg_latency)::integer AS avg_latency_ms,
			       round(k.p95_latency)::integer AS p95_latency_ms
			FROM observed o
			FULL JOIN checks k ON k.monitor_id = o.monitor_id AND k.bucket_start = o.bucket_start
			LEFT JOIN down d ON d.monitor_id = COALESCE(o.monitor_id, k.monitor_id)
			    AND d.bucket_start = COALESCE(o.bucket_start, k.bucket_start)
			""";

	private static final String COLUMNS = "hour, observed_ms, down_ms, checks, failed_checks, avg_latency_ms, p95_latency_ms";

	private final JdbcClient jdbc;

	private final StatsProperties properties;

	HourlyStats(JdbcClient jdbc, StatsProperties properties) {
		this.jdbc = jdbc;
		this.properties = properties;
	}

	/**
	 * Stores the statistics of the hours that ended at least the aggregation delay ago,
	 * at most a day of them per call. Instances that call at once take turns.
	 * @return whether hours remain to be aggregated
	 */
	@Transactional
	public boolean aggregate(Instant now) {
		Instant until = startOfHour(now.minus(properties.aggregationDelay()));
		Instant from = jdbc.sql("SELECT aggregated_until FROM stats_aggregation FOR UPDATE")
			.query((rs, _) -> Optional.ofNullable(instant(rs, "aggregated_until")))
			.single()
			.or(this::firstCheckHour)
			.orElse(until);
		if (!from.isBefore(until)) {
			return false;
		}
		Instant to = from.plus(MAX_BATCH).isBefore(until) ? from.plus(MAX_BATCH) : until;
		jdbc.sql("INSERT INTO monitor_hourly_stats (monitor_id, " + COLUMNS + ") " + COMPUTE.formatted(MAX_COVERAGE, "")
				// The foreign key locks the monitors in this order, as deleting an account does.
				+ """
						ORDER BY monitor_id, hour
						ON CONFLICT (monitor_id, hour) DO UPDATE SET
						    observed_ms = excluded.observed_ms, down_ms = excluded.down_ms, checks = excluded.checks,
						    failed_checks = excluded.failed_checks, avg_latency_ms = excluded.avg_latency_ms,
						    p95_latency_ms = excluded.p95_latency_ms
						""")
			.param("from", utc(from))
			.param("to", utc(to))
			.param("now", utc(now))
			.update();
		jdbc.sql("UPDATE stats_aggregation SET aggregated_until = ?").param(utc(to)).update();
		return to.isBefore(until);
	}

	/**
	 * Deletes old statistics with the incidents of their time, and check results past their
	 * retention once the hours that they cover are aggregated.
	 */
	@Transactional
	public void prune(Instant now) {
		jdbc.sql("""
				DELETE FROM check_results
				WHERE checked_at < LEAST(:retained,
				    COALESCE((SELECT aggregated_until FROM stats_aggregation), '-infinity') - %s)
				""".formatted(MAX_COVERAGE))
			.param("retained", utc(now.minus(properties.checkRetention())))
			.update();
		jdbc.sql("DELETE FROM monitor_hourly_stats WHERE hour < ?")
			.param(utc(now.minus(properties.hourlyRetention())))
			.update();
		jdbc.sql("DELETE FROM incidents WHERE resolved_at < ?")
			.param(utc(now.minus(properties.hourlyRetention())))
			.update();
	}

	/**
	 * The monitor's statistics from {@code from}, rounded down to the start of an hour, to
	 * {@code now}, oldest first. Hours in which the monitor was not watched are left out.
	 */
	@Transactional(readOnly = true)
	public List<HourlyStat> find(long monitorId, Instant from, Instant now) {
		return find(List.of(monitorId), from, now).get(monitorId);
	}

	/** The same for several monitors at once, with an entry for each of them. */
	@Transactional(readOnly = true)
	public Map<Long, List<HourlyStat>> find(Collection<Long> monitorIds, Instant from, Instant now) {
		Map<Long, List<HourlyStat>> stats = new HashMap<>();
		monitorIds.forEach((id) -> stats.put(id, new ArrayList<>()));
		if (stats.isEmpty()) {
			return stats;
		}
		RowCallbackHandler collect = (rs) -> stats.get(rs.getLong("monitor_id")).add(map(rs));
		Instant start = startOfHour(from);
		Instant aggregatedUntil = jdbc.sql("SELECT aggregated_until FROM stats_aggregation")
			.query((rs, _) -> Optional.ofNullable(instant(rs, "aggregated_until")))
			.single()
			.filter(start::isBefore)
			.orElse(start);
		jdbc.sql("SELECT monitor_id, " + COLUMNS + """
				 FROM monitor_hourly_stats
				WHERE monitor_id IN (:monitors) AND hour >= :from AND hour < :to ORDER BY hour
				""")
			.param("monitors", stats.keySet())
			.param("from", utc(start))
			.param("to", utc(aggregatedUntil))
			.query(collect);
		if (aggregatedUntil.isBefore(now)) {
			jdbc.sql("SELECT * FROM (" + COMPUTE.formatted(MAX_COVERAGE, "AND c.monitor_id IN (:monitors)")
					+ ") AS live ORDER BY hour")
				.param("from", utc(aggregatedUntil))
				.param("to", utc(now))
				.param("now", utc(now))
				.param("monitors", stats.keySet())
				.query(collect);
		}
		return stats;
	}

	private Optional<Instant> firstCheckHour() {
		return jdbc.sql("SELECT min(checked_at) AS first_check FROM check_results")
			.query((rs, _) -> Optional.ofNullable(instant(rs, "first_check")))
			.single()
			.map(HourlyStats::startOfHour);
	}

	static Instant startOfHour(Instant instant) {
		return instant.truncatedTo(ChronoUnit.HOURS);
	}

	private static HourlyStat map(ResultSet rs) throws SQLException {
		return new HourlyStat(instant(rs, "hour"), rs.getLong("observed_ms"),
				rs.getLong("down_ms"), rs.getInt("checks"), rs.getInt("failed_checks"),
				rs.getObject("avg_latency_ms", Integer.class), rs.getObject("p95_latency_ms", Integer.class));
	}

}

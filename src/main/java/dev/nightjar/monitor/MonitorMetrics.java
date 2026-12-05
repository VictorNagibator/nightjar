package dev.nightjar.monitor;

import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Monitors by state, across all users and instances: every instance reports the same
 * numbers, so take the maximum, not the sum. Counted every 30 seconds rather than on
 * each scrape.
 */
@Component
class MonitorMetrics {

	private final JdbcClient jdbc;

	private final Map<String, AtomicLong> counts = Map.of("up", new AtomicLong(), "down", new AtomicLong(),
			"pending", new AtomicLong(), "paused", new AtomicLong());

	MonitorMetrics(JdbcClient jdbc, MeterRegistry registry) {
		this.jdbc = jdbc;
		counts.forEach((status, count) -> Gauge.builder("nightjar.monitors", count, AtomicLong::get)
			.description("Monitors of all users by state")
			.tag("status", status)
			.register(registry));
	}

	@Scheduled(fixedDelay = 30, timeUnit = TimeUnit.SECONDS)
	void refresh() {
		Map<String, Long> current = jdbc.sql("""
				SELECT CASE WHEN enabled THEN lower(status) ELSE 'paused' END AS state, count(*) AS monitors
				FROM monitors GROUP BY 1
				""").query((rs, row) -> Map.entry(rs.getString("state"), rs.getLong("monitors")))
			.list()
			.stream()
			.collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
		counts.forEach((status, count) -> count.set(current.getOrDefault(status, 0L)));
	}

}

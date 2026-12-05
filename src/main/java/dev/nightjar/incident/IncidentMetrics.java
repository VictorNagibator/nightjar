package dev.nightjar.incident;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Incidents opened and recovered on this instance, counted once committed, and the
 * incidents open now across all instances: take the maximum of that one, not the sum.
 */
@Component
class IncidentMetrics {

	private final JdbcClient jdbc;

	private final Counter opened;

	private final Counter recovered;

	private final AtomicLong open = new AtomicLong();

	IncidentMetrics(JdbcClient jdbc, MeterRegistry registry) {
		this.jdbc = jdbc;
		this.opened = Counter.builder("nightjar.incidents")
			.description("Incidents opened or recovered")
			.tag("event", "opened")
			.register(registry);
		this.recovered = Counter.builder("nightjar.incidents")
			.description("Incidents opened or recovered")
			.tag("event", "recovered")
			.register(registry);
		Gauge.builder("nightjar.incidents.open", open, AtomicLong::get)
			.description("Incidents not yet resolved")
			.register(registry);
	}

	@TransactionalEventListener
	void on(IncidentEvent event) {
		switch (event) {
			case IncidentEvent.Opened ignored -> opened.increment();
			case IncidentEvent.Recovered ignored -> recovered.increment();
		}
	}

	@Scheduled(fixedDelay = 30, timeUnit = TimeUnit.SECONDS)
	void refresh() {
		open.set(jdbc.sql("SELECT count(*) FROM incidents WHERE resolved_at IS NULL").query(Long.class).single());
	}

}

package dev.nightjar.notification;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Delivery attempts on this instance, and the alerts waiting across all instances: take
 * the maximum of that one, not the sum. A growing queue means Telegram is unreachable.
 */
@Component
class NotificationMetrics {

	private final JdbcClient jdbc;

	private final Counter sent;

	private final Counter failed;

	private final Counter retried;

	private final AtomicLong pending = new AtomicLong();

	NotificationMetrics(JdbcClient jdbc, MeterRegistry registry) {
		this.jdbc = jdbc;
		this.sent = attempts(registry, "sent");
		this.failed = attempts(registry, "failed");
		this.retried = attempts(registry, "retried");
		Gauge.builder("nightjar.notifications.pending", pending, AtomicLong::get)
			.description("Alerts waiting to be delivered")
			.register(registry);
	}

	private static Counter attempts(MeterRegistry registry, String result) {
		return Counter.builder("nightjar.notifications")
			.description("Delivery attempts: sent, failed for good, or to be retried")
			.tag("result", result)
			.register(registry);
	}

	void sent() {
		sent.increment();
	}

	void failed() {
		failed.increment();
	}

	void retried() {
		retried.increment();
	}

	@Scheduled(fixedDelay = 30, timeUnit = TimeUnit.SECONDS)
	void refresh() {
		pending.set(jdbc.sql("SELECT count(*) FROM notification_outbox WHERE status = 'PENDING'")
			.query(Long.class)
			.single());
	}

}

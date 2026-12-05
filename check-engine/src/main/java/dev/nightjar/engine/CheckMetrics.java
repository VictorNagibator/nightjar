package dev.nightjar.engine;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;

/**
 * How the checker works: how long checks take, how they end, and how many run at once.
 * Tags have few values; monitors are not told apart, which would make a series each.
 */
final class CheckMetrics {

	private final MeterRegistry registry;

	private final AtomicInteger active = new AtomicInteger();

	CheckMetrics(MeterRegistry registry, int capacity) {
		this.registry = registry;
		Counter.builder("nightjar.checks.expired")
			.description("Checks not started because they waited past their deadline")
			.register(registry);
		Gauge.builder("nightjar.checks.active", active, AtomicInteger::get)
			.description("Checks running on this instance")
			.register(registry);
		Gauge.builder("nightjar.checks.capacity", () -> capacity)
			.description("Checks this instance may run at once")
			.strongReference(true)
			.register(registry);
	}

	void started() {
		active.incrementAndGet();
	}

	void finished() {
		active.decrementAndGet();
	}

	void expired() {
		registry.counter("nightjar.checks.expired").increment();
	}

	/**
	 * @param result success, failure, or discarded when our own network was down
	 */
	void record(String result, CheckError error, Duration duration) {
		Timer.builder("nightjar.checks")
			.description("Checks of monitors, by how they ended")
			.tag("result", result)
			.tag("error", (error != null) ? error.name() : "none")
			.publishPercentileHistogram()
			.minimumExpectedValue(Duration.ofMillis(10))
			.maximumExpectedValue(Duration.ofSeconds(30))
			.register(registry)
			.record(duration);
	}

}

package dev.nightjar.worker;

import dev.nightjar.engine.CheckMessages;
import dev.nightjar.engine.CheckReport;
import dev.nightjar.engine.CheckRequest;
import dev.nightjar.engine.CheckRunner;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.context.SmartLifecycle;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.AbstractMessageListenerContainer;
import org.springframework.stereotype.Component;

/**
 * Runs each requested check and reports its result. A request is taken as soon as a slot
 * is free and acknowledged before its check ends: should this instance die, its running
 * checks are lost, as they would be in the web application, and nothing is checked twice.
 */
@Component
class CheckWorker implements SmartLifecycle {

	private static final Logger log = LoggerFactory.getLogger(CheckWorker.class);

	private final CheckRunner runner;

	private final KafkaTemplate<String, String> kafka;

	private final Counter invalid;

	private volatile boolean running;

	CheckWorker(CheckRunner runner, KafkaTemplate<String, String> kafka, MeterRegistry registry) {
		this.runner = runner;
		this.kafka = kafka;
		this.invalid = Counter.builder("nightjar.checks.requests.invalid")
			.description("Check requests that could not be read and were skipped")
			.register(registry);
	}

	@KafkaListener(id = "check-requests", topics = CheckMessages.REQUESTS, groupId = "nightjar-checker")
	void receive(String message) throws InterruptedException {
		CheckRequest request;
		try {
			request = CheckMessages.readRequest(message);
		}
		catch (IllegalArgumentException ex) {
			log.warn("Skipping a check request that cannot be read", ex);
			invalid.increment();
			return;
		}
		// Waiting here holds back the next requests, which stay in Kafka for other checkers.
		runner.reserve();
		runner.start(request, this::report);
	}

	private void report(CheckReport report) {
		long monitorId = report.request().monitorId();
		kafka.send(CheckMessages.REPORTS, CheckMessages.key(monitorId), CheckMessages.write(report))
			.whenComplete((_, ex) -> {
				if (ex != null) {
					log.warn("Could not report the check of monitor {}: {}", monitorId, ex.getMessage());
				}
			});
	}

	@Override
	public void start() {
		running = true;
	}

	/**
	 * Lets running checks finish and send their reports. Runs after the listener stops
	 * taking requests and before the producer closes.
	 */
	@Override
	public void stop() {
		try {
			runner.close();
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
		}
		running = false;
	}

	@Override
	public boolean isRunning() {
		return running;
	}

	@Override
	public int getPhase() {
		return AbstractMessageListenerContainer.DEFAULT_PHASE - 100;
	}

}
